package com.tinyperpme;

/**
 * Prices and money are scaled integers so the dump is exact. A float cannot
 * represent 1.15 or 0.07, and two runs have to print the same bytes.
 */
final class Price {
    static final int DECIMAL_PLACES = 4;
    static final long SCALE = 10_000L;

    private Price() {}

    static long parse(String text) {
        return Scaled.parse(text, DECIMAL_PLACES, "px");
    }

    static String format(long raw) {
        return Scaled.format(raw, DECIMAL_PLACES);
    }
}

/** Funding rates use 6 decimal places: 0.010000 is 1%. */
final class Rate {
    static final int DECIMAL_PLACES = 6;
    static final long SCALE = 1_000_000L;

    private Rate() {}

    static long parse(String text) {
        return Scaled.parse(text, DECIMAL_PLACES, "rate");
    }
}

final class Scaled {
    private Scaled() {}

    static long parse(String text, int decimals, String kind) {
        if (text.isEmpty()) {
            throw new IllegalArgumentException(kind + " " + text);
        }
        boolean negative = text.charAt(0) == '-';
        String digits = negative ? text.substring(1) : text;
        int dot = digits.indexOf('.');
        if (dot <= 0 || digits.length() - dot != decimals + 1) {
            throw new IllegalArgumentException(kind + " " + text);
        }
        long whole = Long.parseLong(digits.substring(0, dot));
        int fraction = Integer.parseInt(digits.substring(dot + 1));
        long scale = 1;
        for (int i = 0; i < decimals; i++) {
            scale *= 10;
        }
        long raw = whole * scale + fraction;
        return negative ? -raw : raw;
    }

    static String format(long raw, int decimals) {
        boolean negative = raw < 0;
        long absolute = negative ? -raw : raw;
        long scale = 1;
        for (int i = 0; i < decimals; i++) {
            scale *= 10;
        }
        long whole = absolute / scale;
        long fraction = absolute % scale;
        String frac = Long.toString(fraction);
        while (frac.length() < decimals) {
            frac = "0" + frac;
        }
        return (negative ? "-" : "") + whole + "." + frac;
    }
}

enum Side {
    B, S
}

/** Wire tokens. {@code name()} is what the dump prints. */
enum RejectReason {
    DUP_OID, UNKNOWN, BAD_QTY, BAD_PX, MARGIN, NO_MARK
}

final class Account {
    final String name;
    long balance;
    long position;
    long entryCost;
    long realized;

    Account(String name) {
        this.name = name;
    }
}

final class Order {
    final Side side;
    final long price;
    final String account;
    final String oid;
    long leaves;

    Order(Side side, long price, String account, String oid, long leaves) {
        this.side = side;
        this.price = price;
        this.account = account;
        this.oid = oid;
        this.leaves = leaves;
    }
}

record Reject(int seq, RejectReason reason) {}

/** A transaction waiting for a block, or already taken into one. */
record Pending(int seq, String line, String[] fields) {}

/** One line of the onchain record. */
record TxResult(int block, int seq, String result) {}

/** A fill the engine applied. Used by tests to check that both sides moved the same quantity. */
record AppliedFill(String buyer, String seller, long quantity, long price) {}
