package com.tinyperpme;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        int rc = run(args);
        if (rc != 0) {
            System.exit(rc);
        }
    }

    static int run(String[] args) {
        try {
            if (args.length == 4 && args[0].equals("run")) {
                Session session = Session.run(Files.readAllLines(Path.of(args[1])));
                Files.writeString(Path.of(args[2]), session.log.text());
                Files.writeString(Path.of(args[3]), session.dump());
                return 0;
            }
            if (args.length == 3 && args[0].equals("replay")) {
                Files.writeString(Path.of(args[2]), Session.replay(Files.readString(Path.of(args[1]))).dump());
                return 0;
            }
        } catch (Exception ex) {
            System.err.println(ex.getMessage() == null ? ex.toString() : ex.getMessage());
            return 1;
        }
        System.err.println("usage: tinyperpme run <in> <log> <dump> | replay <log> <dump>");
        return 2;
    }
}

/** Live run and replay. Replay uses recorded block results and does not reorder again. */
final class Session {
    final Engine engine = new Engine();
    final Chain chain = new Chain();
    final Log log = new Log();

    static Session run(List<String> lines) {
        Session session = new Session();
        for (String raw : lines) {
            session.submit(raw);
        }
        return session;
    }

    void submit(String raw) {
        if (Commands.isCommentOrBlank(raw)) {
            return;
        }
        String line = raw.strip();
        log.appendInput(line);
        engine.lastSeq = log.sequence;
        applyInput(log.sequence, line, false, null);
    }

    String dump() {
        return Dump.of(engine, chain);
    }

    static Session replay(String logText) {
        Session session = new Session();
        List<String> rows = Log.lines(logText);
        int expected = 1;
        int i = 0;
        while (i < rows.size()) {
            String raw = rows.get(i);
            if (raw.startsWith("TX ")) {
                throw new IllegalStateException("TX before BLOCK");
            }
            int separator = raw.indexOf(' ');
            if (separator < 0) {
                throw new IllegalStateException("log line " + raw);
            }
            int loggedSequence = Integer.parseInt(raw.substring(0, separator));
            if (loggedSequence != expected) {
                throw new IllegalStateException("seq " + loggedSequence + " expected " + expected);
            }
            expected++;
            session.engine.lastSeq = loggedSequence;
            String line = raw.substring(separator + 1);
            session.log.copyInput(loggedSequence, line);
            i++;
            if (Commands.fields(line)[0].equals("BLOCK")) {
                List<TxResult> recorded = new ArrayList<>();
                while (i < rows.size() && rows.get(i).startsWith("TX ")) {
                    recorded.add(parseTx(rows.get(i)));
                    session.log.appendResult(recorded.get(recorded.size() - 1));
                    i++;
                }
                session.applyInput(loggedSequence, line, true, recorded);
            } else {
                session.applyInput(loggedSequence, line, true, null);
            }
        }
        return session;
    }

    private void applyInput(int seq, String line, boolean replaying, List<TxResult> recorded) {
        String[] fields = Commands.fields(line);
        String kind = fields[0];
        if (kind.equals("CFG")) {
            engine.cfg(Commands.cfg(fields));
            return;
        }
        if (kind.equals("ACCT")) {
            engine.acct(Commands.acct(fields));
            return;
        }
        if (Commands.isTransaction(kind)) {
            Commands.requireTransaction(fields);
            chain.enqueue(new Pending(seq, line, fields));
            return;
        }
        if (kind.equals("BLOCK")) {
            Commands.Block block = Commands.block(fields);
            if (replaying) {
                chain.replayBlock(recorded, engine);
            } else {
                for (TxResult row : chain.include(block.mode(), engine)) {
                    log.appendResult(row);
                }
            }
            return;
        }
        throw new IllegalArgumentException(kind);
    }

    private static TxResult parseTx(String raw) {
        String[] fields = raw.split(" ", 4);
        if (fields.length < 4 || !fields[0].equals("TX")) {
            throw new IllegalStateException("TX " + raw);
        }
        return new TxResult(Integer.parseInt(fields[1]), Integer.parseInt(fields[2]), fields[3]);
    }
}
