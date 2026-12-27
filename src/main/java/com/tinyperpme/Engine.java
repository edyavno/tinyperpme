package com.tinyperpme;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/**
 * Applies setup lines at once, and applies each transaction when a block
 * includes it. Margin is checked at apply time, using the state left by earlier
 * transactions in the same block.
 */
final class Engine {
    /** Basis points in one unit. Distinct from {@link Price#SCALE}. */
    static final long BPS_PER_UNIT = 10_000L;

    long tick;
    long imBps;
    long mmBps;
    boolean configured;
    Long mark;
    final TreeMap<String, Account> accounts = new TreeMap<>();
    final Book book = new Book();
    final List<Reject> rejects = new ArrayList<>();
    final List<AppliedFill> fills = new ArrayList<>();
    final List<AppliedFill> liquidationCloses = new ArrayList<>();
    final Set<String> usedOids = new HashSet<>();
    long shortfall;
    long fundResidual;
    long deposits;
    long withdrawals;
    long liquidationPnl;
    int lastSeq;

    void cfg(Commands.Cfg cfg) {
        if (configured) {
            throw new IllegalStateException("CFG already set");
        }
        if (cfg.tick() <= 0) {
            throw new IllegalArgumentException("tick");
        }
        tick = cfg.tick();
        imBps = cfg.imBps();
        mmBps = cfg.mmBps();
        configured = true;
    }

    void acct(Commands.Acct acct) {
        requireConfigured();
        accounts.putIfAbsent(acct.name(), new Account(acct.name()));
    }

    /** Apply one transaction. Returns OK, or REJ and a reason. */
    String apply(Pending tx) {
        requireConfigured();
        String[] fields = tx.fields();
        return switch (fields[0]) {
            case "DEP" -> {
                Commands.Dep cmd = Commands.dep(fields);
                yield deposit(tx.seq(), cmd.account(), cmd.amount());
            }
            case "WD" -> {
                Commands.Wd cmd = Commands.wd(fields);
                yield withdraw(tx.seq(), cmd.account(), cmd.amount());
            }
            case "NEW" -> newOrder(tx.seq(), Commands.newOrder(fields));
            case "CXL" -> {
                Commands.Cxl cmd = Commands.cxl(fields);
                yield cancel(tx.seq(), cmd.account(), cmd.oid());
            }
            case "MARK" -> mark(tx.seq(), Commands.mark(fields).price());
            case "FUND" -> fund(tx.seq(), Commands.fund(fields).rate());
            case "LIQCHK" -> {
                Commands.liqchk(fields);
                yield liqchk();
            }
            default -> throw new IllegalArgumentException(fields[0]);
        };
    }

    private String deposit(int seq, String name, String amountText) {
        Account account = accounts.get(name);
        if (account == null) {
            return reject(seq, RejectReason.UNKNOWN);
        }
        long amount = parseMoney(amountText);
        if (amount <= 0) {
            return reject(seq, RejectReason.BAD_QTY);
        }
        account.balance += amount;
        deposits += amount;
        return "OK";
    }

    private String withdraw(int seq, String name, String amountText) {
        Account account = accounts.get(name);
        if (account == null) {
            return reject(seq, RejectReason.UNKNOWN);
        }
        long amount = parseMoney(amountText);
        if (amount <= 0) {
            return reject(seq, RejectReason.BAD_QTY);
        }
        if (amount > account.balance) {
            return reject(seq, RejectReason.MARGIN);
        }
        if (equity(account) - amount < imRequired(account, null, 0)) {
            return reject(seq, RejectReason.MARGIN);
        }
        account.balance -= amount;
        withdrawals += amount;
        return "OK";
    }

    private String newOrder(int seq, Commands.New cmd) {
        Account account = accounts.get(cmd.account());
        if (account == null) {
            return reject(seq, RejectReason.UNKNOWN);
        }
        long qty;
        try {
            qty = Long.parseLong(cmd.qty());
        } catch (NumberFormatException ex) {
            return reject(seq, RejectReason.BAD_QTY);
        }
        if (qty < 1) {
            return reject(seq, RejectReason.BAD_QTY);
        }
        Side side;
        try {
            side = Side.valueOf(cmd.side());
        } catch (IllegalArgumentException ex) {
            return reject(seq, RejectReason.BAD_PX);
        }
        Long price = parseValidPrice(cmd.price());
        if (price == null) {
            return reject(seq, RejectReason.BAD_PX);
        }
        String key = cmd.account() + " " + cmd.oid();
        if (usedOids.contains(key)) {
            return reject(seq, RejectReason.DUP_OID);
        }
        boolean reducesOnly = reducesOnly(account, side, qty);
        if (!reducesOnly) {
            if (mark == null) {
                return reject(seq, RejectReason.NO_MARK);
            }
            if (equity(account) < imRequired(account, side, qty)) {
                return reject(seq, RejectReason.MARGIN);
            }
        }
        usedOids.add(key);
        Order aggressor = new Order(side, price, cmd.account(), cmd.oid(), qty);
        book.match(aggressor, (resting, incoming, fillQty, fillPx) -> {
            String buyer = incoming.side == Side.B ? incoming.account : resting.account;
            String seller = incoming.side == Side.S ? incoming.account : resting.account;
            applyFill(accounts.get(buyer), Side.B, fillQty, fillPx);
            applyFill(accounts.get(seller), Side.S, fillQty, fillPx);
            fills.add(new AppliedFill(buyer, seller, fillQty, fillPx));
        });
        if (aggressor.leaves > 0) {
            book.rest(aggressor);
        }
        return "OK";
    }

    private String cancel(int seq, String name, String oid) {
        if (!accounts.containsKey(name) || !book.cancel(name, oid)) {
            return reject(seq, RejectReason.UNKNOWN);
        }
        return "OK";
    }

    private String mark(int seq, String pxText) {
        Long price = parseValidPrice(pxText);
        if (price == null) {
            return reject(seq, RejectReason.BAD_PX);
        }
        mark = price;
        return "OK";
    }

    private String fund(int seq, String rateText) {
        if (mark == null) {
            return reject(seq, RejectReason.NO_MARK);
        }
        long rate = Rate.parse(rateText);
        long absRate = Math.abs(rate);
        for (Account account : accounts.values()) {
            if (account.position == 0) {
                continue;
            }
            long amount = (Math.abs(account.position) * mark * absRate) / Rate.SCALE;
            boolean isLong = account.position > 0;
            boolean pays = (rate > 0 && isLong) || (rate < 0 && !isLong);
            if (pays) {
                account.balance -= amount;
                fundResidual += amount;
            } else if (rate != 0) {
                account.balance += amount;
                fundResidual -= amount;
            }
        }
        return "OK";
    }

    private String liqchk() {
        if (mark == null) {
            return "OK";
        }
        for (Account account : accounts.values()) {
            if (account.position == 0) {
                continue;
            }
            if (equity(account) < mmRequired(account)) {
                book.cancelAccount(account.name);
                long size = Math.abs(account.position);
                Side closeSide = account.position > 0 ? Side.S : Side.B;
                long before = account.realized;
                applyFill(account, closeSide, size, mark);
                liquidationPnl += account.realized - before;
                String buyer = closeSide == Side.B ? account.name : "";
                String seller = closeSide == Side.S ? account.name : "";
                liquidationCloses.add(new AppliedFill(buyer, seller, size, mark));
                if (account.balance < 0) {
                    shortfall += -account.balance;
                    account.balance = 0;
                }
            }
        }
        return "OK";
    }

    boolean reducesOnly(Account account, Side side, long qty) {
        long sameSide = book.resting(account.name, side);
        if (side == Side.S && account.position > 0) {
            return qty + sameSide <= account.position;
        }
        if (side == Side.B && account.position < 0) {
            return qty + sameSide <= -account.position;
        }
        return false;
    }

    /**
     * Integer division rounds toward zero, so a fractional unrealized PnL never
     * inflates equity. Written as position * (mark * size - entryCost) / size.
     */
    long unrealized(Account account) {
        if (account.position == 0 || mark == null) {
            return 0;
        }
        long size = Math.abs(account.position);
        return (account.position * (mark * size - account.entryCost)) / size;
    }

    long equity(Account account) {
        return account.balance + unrealized(account);
    }

    /**
     * Spec section 7: worst-case long or short size if every resting order fills,
     * plus any extra order under consideration, times mark times imBps.
     */
    long imRequired(Account account, Side extraSide, long extraQty) {
        if (mark == null) {
            return 0;
        }
        long up = account.position + book.resting(account.name, Side.B);
        long down = account.position - book.resting(account.name, Side.S);
        if (extraSide == Side.B) {
            up += extraQty;
        } else if (extraSide == Side.S) {
            down -= extraQty;
        }
        long worst = Math.max(up, -down);
        return ceilDiv(worst * mark * imBps, BPS_PER_UNIT);
    }

    long mmRequired(Account account) {
        if (mark == null || account.position == 0) {
            return 0;
        }
        return ceilDiv(Math.abs(account.position) * mark * mmBps, BPS_PER_UNIT);
    }

    /**
     * Opening adds notional to entry cost. Reducing realizes PnL toward zero and
     * leaves any leftover fraction in the entry cost. Flipping closes, then opens
     * the rest at the fill price.
     */
    void applyFill(Account account, Side side, long qty, long px) {
        long signed = side == Side.B ? qty : -qty;
        if (account.position == 0 || Long.signum(account.position) == Long.signum(signed)) {
            account.position += signed;
            account.entryCost += px * qty;
            return;
        }
        long size = Math.abs(account.position);
        long closeQty = Math.min(qty, size);
        long pnl;
        if (account.position > 0) {
            pnl = (closeQty * (px * size - account.entryCost)) / size;
        } else {
            pnl = (closeQty * (account.entryCost - px * size)) / size;
        }
        account.realized += pnl;
        account.balance += pnl;
        if (closeQty == size) {
            account.entryCost = 0;
            account.position = 0;
        } else {
            account.entryCost -= entryCostClosed(account.position > 0, px, closeQty, pnl);
            account.position += account.position > 0 ? -closeQty : closeQty;
        }
        long rest = qty - closeQty;
        if (rest > 0) {
            account.position = side == Side.B ? rest : -rest;
            account.entryCost = px * rest;
        }
    }

    /**
     * Closed-part entry cost. PnL already rounded toward zero, so the leftover
     * fraction stays in the remaining entry cost.
     */
    static long entryCostClosed(boolean longPosition, long px, long closeQty, long pnl) {
        return longPosition ? px * closeQty - pnl : px * closeQty + pnl;
    }

    private String reject(int seq, RejectReason reason) {
        rejects.add(new Reject(seq, reason));
        return "REJ " + reason;
    }

    /** Parse a tick-aligned positive price, or null if the text is not a valid price. */
    private Long parseValidPrice(String pxText) {
        long price;
        try {
            price = Price.parse(pxText);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        if (price <= 0 || price % tick != 0) {
            return null;
        }
        return price;
    }

    private long parseMoney(String text) {
        try {
            return Price.parse(text);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("amount " + text);
        }
    }

    private void requireConfigured() {
        if (!configured) {
            throw new IllegalStateException("CFG first");
        }
    }

    static long ceilDiv(long a, long b) {
        if (a <= 0) {
            return 0;
        }
        return (a + b - 1) / b;
    }
}
