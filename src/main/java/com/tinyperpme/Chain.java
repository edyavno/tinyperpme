package com.tinyperpme;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * Mock onchain part. Transactions wait here until BLOCK. N keeps submission
 * order, R reverses it, and F records the first transaction as FAILED.
 */
final class Chain {
    final List<Pending> pending = new ArrayList<>();
    final List<TxResult> record = new ArrayList<>();
    int blockNumber;

    void enqueue(Pending tx) {
        pending.add(tx);
    }

    /** Live path: take every waiting transaction, order them, apply, and record. */
    List<TxResult> include(String mode, Engine engine) {
        blockNumber++;
        List<Pending> batch = new ArrayList<>(pending);
        pending.clear();
        if (mode.equals("R")) {
            Collections.reverse(batch);
        } else if (!mode.equals("N") && !mode.equals("F")) {
            throw new IllegalArgumentException("BLOCK " + mode);
        }
        List<TxResult> results = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            Pending tx = batch.get(i);
            String result;
            if (mode.equals("F") && i == 0) {
                result = "FAILED";
            } else {
                result = engine.apply(tx);
            }
            TxResult row = new TxResult(blockNumber, tx.seq(), result);
            results.add(row);
            record.add(row);
        }
        return results;
    }

    /**
     * Replay path: apply the recorded block results in the recorded order.
     * Does not reverse or fail again from the BLOCK mode.
     */
    void replayBlock(List<TxResult> recorded, Engine engine) {
        blockNumber++;
        if (recorded.isEmpty()) {
            if (!pending.isEmpty()) {
                throw new IllegalStateException("block " + blockNumber + " missing TX lines");
            }
            return;
        }
        if (recorded.size() != pending.size()) {
            throw new IllegalStateException("block " + blockNumber + " TX count");
        }
        for (TxResult row : recorded) {
            if (row.block() != blockNumber) {
                throw new IllegalStateException("block " + row.block() + " expected " + blockNumber);
            }
            Pending tx = take(row.seq());
            String result;
            if (row.result().equals("FAILED")) {
                result = "FAILED";
            } else {
                result = engine.apply(tx);
                if (!result.equals(row.result())) {
                    throw new IllegalStateException("TX " + row.seq() + " " + result + " expected " + row.result());
                }
            }
            record.add(new TxResult(blockNumber, tx.seq(), result));
        }
        if (!pending.isEmpty()) {
            throw new IllegalStateException("block " + blockNumber + " leftover pending");
        }
    }

    private Pending take(int seq) {
        Iterator<Pending> it = pending.iterator();
        while (it.hasNext()) {
            Pending tx = it.next();
            if (tx.seq() == seq) {
                it.remove();
                return tx;
            }
        }
        throw new IllegalStateException("pending seq " + seq);
    }
}
