package com.tinyperpme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class EngineTest {
    static final String MAIN = """
            CFG 0.0100 1000 500
            ACCT A
            ACCT B
            ACCT C
            DEP A 1000.0000
            DEP B 1000.0000
            DEP C 50.0000
            MARK 100.0000
            NEW A a1 S 10 100.0000
            NEW B b1 B 10 100.0000
            BLOCK
            MARK 110.0000
            NEW C c1 B 10 110.0000
            FUND 0.010000
            BLOCK
            MARK 200.0000
            LIQCHK
            BLOCK
            """;

    static final String MAIN_DUMP = """
            MARK  200.0000
            ACCT A 11.0000 0 0.0000 -1000.0000
            ACCT B 989.0000 10 1000.0000 0.0000
            ACCT C 50.0000 0 0.0000 0.0000
            REJ 13 MARGIN
            TX 1 5 OK
            TX 1 6 OK
            TX 1 7 OK
            TX 1 8 OK
            TX 1 9 OK
            TX 1 10 OK
            TX 2 12 OK
            TX 2 13 REJ MARGIN
            TX 2 14 OK
            TX 3 16 OK
            TX 3 17 OK
            SHORTFALL 0.0000
            FUNDRES 0.0000
            END 18
            """;

    @Test
    void priceIsScaledInteger() {
        // Prices and rates parse and format as scaled integers, never floats.
        assertEquals(1005000L, Price.parse("100.5000"));
        assertEquals(1000000L, Price.parse("100.0000"));
        assertEquals("200.0000", Price.format(2000000));
        assertEquals("-1000.0000", Price.format(-10000000));
        assertEquals(10000L, Rate.parse("0.010000"));
        assertEquals(-10000L, Rate.parse("-0.010000"));
    }

    @Test
    void mainExampleDumpMatchesSpec() {
        // Spec section 13 dump for the main worked example.
        Session session = Fixture.run(MAIN);
        assertEquals(MAIN_DUMP, session.dump());
        Fixture.invariants(session);
        Fixture.afterLiqchkSafe(session);
    }

    @Test
    void reversedBlockRejectsOrdersWithNoMark() {
        // BLOCK R applies orders before MARK, so both orders reject with NO_MARK.
        Session session = Fixture.run(MAIN.replace("BLOCK\nMARK 110", "BLOCK R\nMARK 110"));
        assertEquals("""
                MARK  200.0000
                ACCT A 1000.0000 0 0.0000 0.0000
                ACCT B 1000.0000 0 0.0000 0.0000
                ACCT C 50.0000 0 0.0000 0.0000
                REJ 10 NO_MARK
                REJ 9 NO_MARK
                REJ 13 MARGIN
                TX 1 10 REJ NO_MARK
                TX 1 9 REJ NO_MARK
                TX 1 8 OK
                TX 1 7 OK
                TX 1 6 OK
                TX 1 5 OK
                TX 2 12 OK
                TX 2 13 REJ MARGIN
                TX 2 14 OK
                TX 3 16 OK
                TX 3 17 OK
                SHORTFALL 0.0000
                FUNDRES 0.0000
                END 18
                """, session.dump());
        Fixture.invariants(session);
    }

    @Test
    void shortfallVariant() {
        // Without funding and with mark 210, liquidation leaves a 100 shortfall.
        Session session = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                ACCT C
                DEP A 1000.0000
                DEP B 1000.0000
                DEP C 50.0000
                MARK 100.0000
                NEW A a1 S 10 100.0000
                NEW B b1 B 10 100.0000
                BLOCK
                MARK 110.0000
                NEW C c1 B 10 110.0000
                BLOCK
                MARK 210.0000
                LIQCHK
                BLOCK
                """);
        assertEquals("""
                MARK  210.0000
                ACCT A 0.0000 0 0.0000 -1100.0000
                ACCT B 1000.0000 10 1000.0000 0.0000
                ACCT C 50.0000 0 0.0000 0.0000
                REJ 13 MARGIN
                TX 1 5 OK
                TX 1 6 OK
                TX 1 7 OK
                TX 1 8 OK
                TX 1 9 OK
                TX 1 10 OK
                TX 2 12 OK
                TX 2 13 REJ MARGIN
                TX 3 15 OK
                TX 3 16 OK
                SHORTFALL 100.0000
                FUNDRES 0.0000
                END 17
                """, session.dump());
        Fixture.invariants(session);
        Fixture.afterLiqchkSafe(session);
    }

    @Test
    void blockFFailsFirstAndAppliesTheRest() {
        // BLOCK F records the first transaction as FAILED and still applies the rest.
        Session session = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                DEP A 100.0000
                DEP A 25.0000
                BLOCK F
                """);
        String dump = session.dump();
        assertTrue(dump.contains("ACCT A 25.0000 0 0.0000 0.0000"));
        assertTrue(dump.contains("TX 1 3 FAILED"));
        assertTrue(dump.contains("TX 1 4 OK"));
        assertFalse(dump.contains("ACCT A 125.0000"));
        Fixture.invariants(session);

        Session empty = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                BLOCK F
                """);
        assertTrue(empty.dump().contains("ACCT A 0.0000 0 0.0000 0.0000"));
        assertTrue(empty.dump().contains("END 3"));
        Fixture.replayMatches(empty);
    }

    @Test
    void replayMatchesLiveRun() {
        // Replay of the live log must match the live dump for N and R blocks.
        Session session = Fixture.run(MAIN);
        Fixture.replayMatches(session);
        Fixture.replayMatches(Fixture.run(MAIN.replace("BLOCK\nMARK 110", "BLOCK R\nMARK 110")));
    }

    @Test
    void matchingPriceTimeAndRestingPrice() {
        // Price-time priority and fills at the resting order's price.
        Session session = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                ACCT C
                DEP A 10000.0000
                DEP B 10000.0000
                DEP C 10000.0000
                MARK 100.0000
                NEW A a1 S 5 100.0000
                NEW B b1 S 5 100.0000
                NEW A a2 S 5 99.0000
                BLOCK
                NEW C c1 B 12 100.0000
                BLOCK
                """);
        String dump = session.dump();
        assertTrue(dump.contains("BOOK  S 100.0000 B b1 3"));
        assertEquals(3, session.engine.fills.size());
        assertEquals(5, session.engine.fills.get(0).quantity());
        assertEquals(990000L, session.engine.fills.get(0).price());
        assertEquals("A", session.engine.fills.get(0).seller());
        assertEquals(5, session.engine.fills.get(1).quantity());
        assertEquals(1000000L, session.engine.fills.get(1).price());
        assertEquals("A", session.engine.fills.get(1).seller());
        assertEquals(2, session.engine.fills.get(2).quantity());
        assertEquals("B", session.engine.fills.get(2).seller());
        assertEquals(-10, session.engine.accounts.get("A").position);
        assertEquals(-2, session.engine.accounts.get("B").position);
        assertEquals(12, session.engine.accounts.get("C").position);
        Fixture.invariants(session);
    }

    @Test
    void cancelRemovesRestingOrder() {
        // CXL removes a resting order; a missing order rejects with UNKNOWN.
        Session session = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 1000.0000
                DEP B 1000.0000
                MARK 100.0000
                NEW A a1 S 10 100.0000
                CXL A a1
                BLOCK
                NEW B b1 B 10 100.0000
                BLOCK
                """);
        String dump = session.dump();
        assertTrue(dump.contains("BOOK  B 100.0000 B b1 10"));
        assertEquals(0, session.engine.accounts.get("A").position);
        assertEquals(0, session.engine.accounts.get("B").position);
        Fixture.invariants(session);

        Session missing = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                CXL A nope
                BLOCK
                """);
        assertTrue(missing.dump().contains("REJ 3 UNKNOWN"));
        Fixture.replayMatches(missing);
    }

    @Test
    void withdrawalRejectsAndAccepts() {
        // Withdrawals succeed when cash and margin allow, and reject with MARGIN otherwise.
        Session ok = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                DEP A 1000.0000
                WD A 100.0000
                BLOCK
                """);
        assertTrue(ok.dump().contains("ACCT A 900.0000 0 0.0000 0.0000"));
        Fixture.invariants(ok);

        Session tooMuch = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                DEP A 100.0000
                WD A 100.0001
                BLOCK
                """);
        assertTrue(tooMuch.dump().contains("REJ 4 MARGIN"));
        assertTrue(tooMuch.dump().contains("ACCT A 100.0000 0 0.0000 0.0000"));

        Session leavesMargin = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 1000.0000
                DEP B 1000.0000
                MARK 100.0000
                NEW A a1 S 10 100.0000
                NEW B b1 B 10 100.0000
                BLOCK
                WD A 950.0000
                BLOCK
                """);
        assertTrue(leavesMargin.dump().contains("REJ 10 MARGIN"));
        assertTrue(leavesMargin.dump().contains("ACCT A 1000.0000 -10 1000.0000 0.0000"));
        Fixture.invariants(leavesMargin);
    }

    @Test
    void marginRejectsAndRiskReducingOrders() {
        // New risk needs a mark and initial margin; a reduce-only order is still allowed.
        Session noMark = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                DEP A 1000.0000
                NEW A a1 B 1 100.0000
                BLOCK
                """);
        assertTrue(noMark.dump().contains("REJ 4 NO_MARK"));

        Session margin = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT C
                DEP C 50.0000
                MARK 110.0000
                NEW C c1 B 10 110.0000
                BLOCK
                """);
        assertTrue(margin.dump().contains("REJ 5 MARGIN"));
        assertFalse(margin.dump().contains("BOOK "));

        Session reduce = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 100.0000
                DEP B 10000.0000
                MARK 100.0000
                NEW A a1 B 10 100.0000
                NEW B b1 S 10 100.0000
                BLOCK
                MARK 50.0000
                NEW A a2 S 10 50.0000
                NEW B b2 B 10 50.0000
                BLOCK
                """);
        String dump = reduce.dump();
        assertFalse(dump.contains("REJ 11"));
        assertEquals(0, reduce.engine.accounts.get("A").position);
        Fixture.invariants(reduce);
    }

    @Test
    void fundingPaysAndResidual() {
        // Funding moves cash between longs and shorts; leftover after liquidation is residual.
        Session session = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 1000.0000
                DEP B 1000.0000
                MARK 100.0000
                NEW A a1 S 10 100.0000
                NEW B b1 B 10 100.0000
                BLOCK
                FUND 0.010000
                BLOCK
                """);
        assertTrue(session.dump().contains("ACCT A 1010.0000 -10 1000.0000 0.0000"));
        assertTrue(session.dump().contains("ACCT B 990.0000 10 1000.0000 0.0000"));
        assertTrue(session.dump().contains("FUNDRES 0.0000"));
        Fixture.invariants(session);

        Session negative = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 1000.0000
                DEP B 1000.0000
                MARK 100.0000
                NEW A a1 S 10 100.0000
                NEW B b1 B 10 100.0000
                BLOCK
                FUND -0.010000
                BLOCK
                """);
        assertTrue(negative.dump().contains("ACCT A 990.0000 -10 1000.0000 0.0000"));
        assertTrue(negative.dump().contains("ACCT B 1010.0000 10 1000.0000 0.0000"));
        Fixture.invariants(negative);

        Session rounded = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 1000.0000
                DEP B 1000.0000
                MARK 100.0000
                NEW A a1 S 1 100.0000
                NEW B b1 B 1 100.0000
                BLOCK
                FUND 0.000001
                BLOCK
                """);
        // 1 * 100.0000 * 0.000001 = 0.0001 exactly, residual 0.
        assertTrue(rounded.dump().contains("FUNDRES 0.0000"));
        Fixture.invariants(rounded);

        Session leftover = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 1000.0000
                DEP B 1000.0000
                MARK 100.0000
                NEW A a1 S 10 100.0000
                NEW B b1 B 10 100.0000
                BLOCK
                MARK 200.0000
                LIQCHK
                BLOCK
                FUND 0.010000
                BLOCK
                """);
        // A was liquidated, so B pays 10 * 200 * 1% = 20 and nobody receives it.
        assertTrue(leftover.dump().contains("ACCT B 980.0000 10 1000.0000 0.0000"));
        assertTrue(leftover.dump().contains("FUNDRES 20.0000"));
        Fixture.invariants(leftover);
    }

    @Test
    void rejectsDupOidBadQtyBadPxUnknown() {
        // Duplicate oid, bad quantity, off-tick price, and unknown account each reject.
        Session session = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                DEP A 1000.0000
                MARK 100.0000
                NEW A a1 B 1 100.0000
                BLOCK
                NEW A a1 B 1 100.0000
                NEW A a2 B 0 100.0000
                NEW A a3 B 1 100.0050
                NEW Z z1 B 1 100.0000
                BLOCK
                """);
        String dump = session.dump();
        assertTrue(dump.contains("REJ 7 DUP_OID"));
        assertTrue(dump.contains("REJ 8 BAD_QTY"));
        assertTrue(dump.contains("REJ 9 BAD_PX"));
        assertTrue(dump.contains("REJ 10 UNKNOWN"));
        Fixture.invariants(session);
    }

    @Test
    void pendingUntilBlockAndComments() {
        // Comments are dropped, and a deposit waits in PENDING until BLOCK.
        Session session = Fixture.run("""
                # setup
                CFG 0.0100 1000 500
                ACCT A
                DEP A 10.0000
                """);
        String dump = session.dump();
        assertTrue(dump.contains("PENDING 3 DEP A 10.0000"));
        assertTrue(dump.contains("ACCT A 0.0000 0 0.0000 0.0000"));
        assertTrue(dump.contains("END 3"));
        Fixture.invariants(session);
    }

    @Test
    void flipAndPartialCloseRounding() {
        // A partial close realizes PnL toward zero and leaves the leftover in entry cost.
        Session session = Fixture.run("""
                CFG 0.0100 1000 500
                ACCT A
                ACCT B
                DEP A 10000.0000
                DEP B 10000.0000
                MARK 100.0000
                NEW A a1 B 3 10.0000
                NEW B b1 S 3 10.0000
                BLOCK
                NEW A a2 S 1 11.0000
                NEW B b2 B 1 11.0000
                BLOCK
                """);
        Account a = session.engine.accounts.get("A");
        assertEquals(2, a.position);
        // Entry cost 30.0000 for 3 at 10. Close 1 at 11: PnL = 1.0000, leftover stays in entry cost 20.0000.
        assertEquals(200000L, a.entryCost);
        assertEquals(10000L, a.realized);
        Fixture.invariants(session);
    }

    @Test
    void cliRunAndReplay() throws Exception {
        // CLI run writes a dump that replay reproduces, and a bad verb exits 2.
        Path dir = Files.createTempDirectory("tinyperpme");
        Path in = dir.resolve("in.txt");
        Path log = dir.resolve("run.log");
        Path dump = dir.resolve("live.txt");
        Path again = dir.resolve("replay.txt");
        Files.writeString(in, MAIN);
        assertEquals(0, Main.run(new String[] {"run", in.toString(), log.toString(), dump.toString()}));
        assertEquals(0, Main.run(new String[] {"replay", log.toString(), again.toString()}));
        assertEquals(Files.readString(dump), Files.readString(again));
        assertEquals(MAIN_DUMP, Files.readString(dump));
        assertEquals(2, Main.run(new String[] {"nope"}));
    }
}
