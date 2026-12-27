package com.tinyperpme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Fixture {
    private Fixture() {}

    static Session run(String script) {
        return Session.run(lines(script));
    }

    private static List<String> lines(String script) {
        var out = new ArrayList<String>();
        for (String line : script.strip().split("\n")) {
            String t = line.strip();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    static void replayMatches(Session live) {
        String dump = live.dump();
        Session replayed = Session.replay(live.log.text());
        assertEquals(dump, replayed.dump());
        assertEquals(live.log.text(), replayed.log.text());
    }

    /**
     * Spec section 12. A trade moves the same quantity from seller to buyer.
     * Cash identity after a shortfall floors a negative balance:
     * balances + funding residual - shortfall = deposits - withdrawals + liquidation PnL.
     */
    static void invariants(Session session) {
        Engine engine = session.engine;
        Chain chain = session.chain;
        Map<String, Long> pos = new HashMap<>();
        for (AppliedFill fill : engine.fills) {
            assertTrue(fill.quantity() > 0, "fill qty");
            pos.merge(fill.buyer(), fill.quantity(), Long::sum);
            pos.merge(fill.seller(), -fill.quantity(), Long::sum);
        }
        for (AppliedFill close : engine.liquidationCloses) {
            if (!close.buyer().isEmpty()) {
                pos.merge(close.buyer(), close.quantity(), Long::sum);
            }
            if (!close.seller().isEmpty()) {
                pos.merge(close.seller(), -close.quantity(), Long::sum);
            }
        }
        for (Account account : engine.accounts.values()) {
            assertEquals(pos.getOrDefault(account.name, 0L), account.position, "position " + account.name);
        }

        long balances = 0;
        for (Account account : engine.accounts.values()) {
            balances += account.balance;
        }
        long cash = engine.deposits - engine.withdrawals + engine.liquidationPnl;
        assertEquals(cash, balances + engine.fundResidual - engine.shortfall, "cash identity");

        Set<Integer> pendingSeq = new HashSet<>();
        for (Pending tx : chain.pending) {
            assertTrue(pendingSeq.add(tx.seq()), "dup pending " + tx.seq());
        }
        Set<Integer> txSeq = new HashSet<>();
        for (TxResult row : chain.record) {
            assertTrue(txSeq.add(row.seq()), "dup tx " + row.seq());
            assertFalse(pendingSeq.contains(row.seq()), "pending and tx " + row.seq());
        }
        for (String raw : Log.lines(session.log.text())) {
            if (raw.startsWith("TX ")) {
                continue;
            }
            int sp = raw.indexOf(' ');
            String line = raw.substring(sp + 1);
            if (Commands.isTransaction(line.split(" ")[0])) {
                int seq = Integer.parseInt(raw.substring(0, sp));
                assertTrue(pendingSeq.contains(seq) || txSeq.contains(seq), "missing tx " + seq);
            }
        }
        replayMatches(session);
    }

    static void afterLiqchkSafe(Session session) {
        Engine engine = session.engine;
        if (engine.mark == null) {
            return;
        }
        for (Account account : engine.accounts.values()) {
            if (account.position == 0) {
                continue;
            }
            assertTrue(engine.equity(account) >= engine.mmRequired(account),
                    account.name + " below maintenance after LIQCHK");
        }
    }
}
