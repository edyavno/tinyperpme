package com.tinyperpme;

import java.util.ArrayList;
import java.util.List;

/**
 * One writer. Input lines are numbered from 1 and appended before they are
 * handled. Block results are appended right after the BLOCK line, without a
 * new sequence number, so END stays equal to the last input line.
 */
final class Log {
    private final StringBuilder text = new StringBuilder();
    int sequence;

    void appendInput(String line) {
        sequence++;
        text.append(sequence).append(' ').append(line).append('\n');
    }

    /** Replay copies a numbered input line without inventing a new sequence. */
    void copyInput(int loggedSequence, String line) {
        sequence = loggedSequence;
        text.append(loggedSequence).append(' ').append(line).append('\n');
    }

    void appendResult(TxResult row) {
        text.append("TX ").append(row.block()).append(' ').append(row.seq()).append(' ').append(row.result()).append('\n');
    }

    String text() {
        return text.toString();
    }

    static List<String> lines(String logText) {
        List<String> out = new ArrayList<>();
        for (String raw : logText.split("\n", -1)) {
            if (!raw.isEmpty()) {
                out.add(raw);
            }
        }
        return out;
    }
}
