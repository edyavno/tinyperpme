package com.tinyperpme;

/**
 * Canonical dump. MARK and BOOK use two spaces after the tag, matching the
 * worked example. Other tags use one space. The file ends with a newline.
 */
final class Dump {
    private Dump() {}

    static String of(Engine engine, Chain chain) {
        StringBuilder out = new StringBuilder();
        long mark = engine.mark == null ? 0 : engine.mark;
        out.append("MARK  ").append(Price.format(mark)).append('\n');
        for (Order order : engine.book.dumpOrder()) {
            out.append("BOOK  ").append(order.side).append(' ').append(Price.format(order.price)).append(' ')
                    .append(order.account).append(' ').append(order.oid).append(' ').append(order.leaves).append('\n');
        }
        for (Account account : engine.accounts.values()) {
            out.append("ACCT ").append(account.name).append(' ').append(Price.format(account.balance)).append(' ')
                    .append(account.position).append(' ').append(Price.format(account.entryCost)).append(' ')
                    .append(Price.format(account.realized)).append('\n');
        }
        for (Reject reject : engine.rejects) {
            out.append("REJ ").append(reject.seq()).append(' ').append(reject.reason()).append('\n');
        }
        for (Pending tx : chain.pending) {
            out.append("PENDING ").append(tx.seq()).append(' ').append(tx.line()).append('\n');
        }
        for (TxResult row : chain.record) {
            out.append("TX ").append(row.block()).append(' ').append(row.seq()).append(' ').append(row.result()).append('\n');
        }
        out.append("SHORTFALL ").append(Price.format(engine.shortfall)).append('\n');
        out.append("FUNDRES ").append(Price.format(engine.fundResidual)).append('\n');
        out.append("END ").append(engine.lastSeq).append('\n');
        return out.toString();
    }
}
