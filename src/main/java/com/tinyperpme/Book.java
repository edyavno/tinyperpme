package com.tinyperpme;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Price-time book for the one contract. Buys rest highest price first, sells
 * lowest price first. At the same price the earlier order comes first. A trade
 * fills at the resting order's price.
 */
final class Book {
    final TreeMap<Long, ArrayDeque<Order>> bids = new TreeMap<>();
    final TreeMap<Long, ArrayDeque<Order>> asks = new TreeMap<>();

    interface FillSink {
        void fill(Order resting, Order aggressor, long quantity, long price);
    }

    void match(Order aggressor, FillSink sink) {
        NavigableMap<Long, ArrayDeque<Order>> opposite = opposite(aggressor.side);
        while (aggressor.leaves > 0 && !opposite.isEmpty()) {
            var level = opposite.firstEntry();
            if (!crosses(aggressor, level.getKey())) {
                break;
            }
            ArrayDeque<Order> queue = level.getValue();
            Order resting = queue.peekFirst();
            long fillQuantity = Math.min(aggressor.leaves, resting.leaves);
            aggressor.leaves -= fillQuantity;
            resting.leaves -= fillQuantity;
            sink.fill(resting, aggressor, fillQuantity, resting.price);
            if (resting.leaves == 0) {
                queue.removeFirst();
                if (queue.isEmpty()) {
                    opposite.remove(level.getKey());
                }
            }
        }
    }

    void rest(Order order) {
        NavigableMap<Long, ArrayDeque<Order>> levels = order.side == Side.B ? bids : asks;
        levels.computeIfAbsent(order.price, price -> new ArrayDeque<>()).addLast(order);
    }

    Order find(String account, String oid) {
        for (Order order : dumpOrder()) {
            if (order.account.equals(account) && order.oid.equals(oid)) {
                return order;
            }
        }
        return null;
    }

    boolean cancel(String account, String oid) {
        Order order = find(account, oid);
        if (order == null) {
            return false;
        }
        remove(order);
        return true;
    }

    void cancelAccount(String account) {
        for (Order order : dumpOrder()) {
            if (order.account.equals(account)) {
                remove(order);
            }
        }
    }

    long resting(String account, Side side) {
        long total = 0;
        for (Order order : dumpOrder()) {
            if (order.account.equals(account) && order.side == side) {
                total += order.leaves;
            }
        }
        return total;
    }

    /** Buys high to low, then sells low to high. Same price keeps arrival order. */
    List<Order> dumpOrder() {
        List<Order> out = new ArrayList<>();
        for (ArrayDeque<Order> level : bids.descendingMap().values()) {
            out.addAll(level);
        }
        for (ArrayDeque<Order> level : asks.values()) {
            out.addAll(level);
        }
        return out;
    }

    private void remove(Order order) {
        NavigableMap<Long, ArrayDeque<Order>> levels = order.side == Side.B ? bids : asks;
        ArrayDeque<Order> queue = levels.get(order.price);
        if (queue == null) {
            return;
        }
        queue.remove(order);
        if (queue.isEmpty()) {
            levels.remove(order.price);
        }
    }

    private NavigableMap<Long, ArrayDeque<Order>> opposite(Side side) {
        if (side == Side.B) {
            return asks;
        }
        return bids.descendingMap();
    }

    private static boolean crosses(Order aggressor, long restingPrice) {
        if (aggressor.side == Side.B) {
            return restingPrice <= aggressor.price;
        }
        return restingPrice >= aggressor.price;
    }
}
