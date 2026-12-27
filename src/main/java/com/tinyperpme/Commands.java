package com.tinyperpme;

/**
 * Positional text, not key=value. The indexes are the file format, so they live
 * here and the engine sees named fields.
 */
final class Commands {
    private Commands() {}

    record Cfg(long tick, long imBps, long mmBps) {}

    record Acct(String name) {}

    record Block(String mode) {}

    record Dep(String account, String amount) {}

    record Wd(String account, String amount) {}

    record New(String account, String oid, String side, String qty, String price) {}

    record Cxl(String account, String oid) {}

    record Mark(String price) {}

    record Fund(String rate) {}

    record Liqchk() {}

    static String[] fields(String line) {
        return line.split(" ");
    }

    static boolean isCommentOrBlank(String raw) {
        String text = raw.strip();
        return text.isEmpty() || text.charAt(0) == '#';
    }

    static boolean isTransaction(String kind) {
        return switch (kind) {
            case "DEP", "WD", "NEW", "CXL", "MARK", "FUND", "LIQCHK" -> true;
            default -> false;
        };
    }

    static Cfg cfg(String[] fields) {
        require(fields, 4, "CFG");
        return new Cfg(Price.parse(fields[1]), Long.parseLong(fields[2]), Long.parseLong(fields[3]));
    }

    static Acct acct(String[] fields) {
        require(fields, 2, "ACCT");
        return new Acct(fields[1]);
    }

    static Block block(String[] fields) {
        if (fields.length == 1) {
            return new Block("N");
        }
        require(fields, 2, "BLOCK");
        String mode = fields[1];
        if (!mode.equals("N") && !mode.equals("R") && !mode.equals("F")) {
            throw new IllegalArgumentException("BLOCK " + mode);
        }
        return new Block(mode);
    }

    static Dep dep(String[] fields) {
        require(fields, 3, "DEP");
        return new Dep(fields[1], fields[2]);
    }

    static Wd wd(String[] fields) {
        require(fields, 3, "WD");
        return new Wd(fields[1], fields[2]);
    }

    static New newOrder(String[] fields) {
        require(fields, 6, "NEW");
        return new New(fields[1], fields[2], fields[3], fields[4], fields[5]);
    }

    static Cxl cxl(String[] fields) {
        require(fields, 3, "CXL");
        return new Cxl(fields[1], fields[2]);
    }

    static Mark mark(String[] fields) {
        require(fields, 2, "MARK");
        return new Mark(fields[1]);
    }

    static Fund fund(String[] fields) {
        require(fields, 2, "FUND");
        return new Fund(fields[1]);
    }

    static Liqchk liqchk(String[] fields) {
        require(fields, 1, "LIQCHK");
        return new Liqchk();
    }

    static void requireTransaction(String[] fields) {
        switch (fields[0]) {
            case "DEP", "WD" -> require(fields, 3, fields[0]);
            case "NEW" -> require(fields, 6, "NEW");
            case "CXL" -> require(fields, 3, "CXL");
            case "MARK" -> require(fields, 2, "MARK");
            case "FUND" -> require(fields, 2, "FUND");
            case "LIQCHK" -> require(fields, 1, "LIQCHK");
            default -> throw new IllegalArgumentException(fields[0]);
        }
    }

    private static void require(String[] fields, int count, String kind) {
        if (fields.length != count) {
            throw new IllegalArgumentException(kind + " arity " + fields.length);
        }
    }
}
