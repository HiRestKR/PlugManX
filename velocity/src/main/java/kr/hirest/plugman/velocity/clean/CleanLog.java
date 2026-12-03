package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * What the cleaners of one unload counted and could not clean. Counts are keyed by the part after {@code clean.} of a
 * {@link MessageKey} and summed over passes; residues are finished catalogue text, made by the renderer given at the
 * start, one line each. Any thread; every method is synchronized.
 */
public final class CleanLog {
    /** One step that may throw. */
    @FunctionalInterface
    public interface Attempt {
        void run() throws Throwable;
    }

    private static final String CLEAN = "clean.";
    private static final int ARGUMENT_LIMIT = 200;

    private final Function<Reason, String> text;
    private final Map<String, Integer> counts = new LinkedHashMap<>();
    private final List<String> residues = new ArrayList<>();

    /**
     * @param text turns a residue into plain text (the messages of PlugManX; a test passes its own)
     */
    public CleanLog(Function<Reason, String> text) {
        this.text = Objects.requireNonNull(text, "text");
    }

    /** Adds {@code n} (nothing when it is not positive) to the count of a {@code clean.*} key. */
    public synchronized void count(MessageKey clean, int n) {
        if (!clean.path().startsWith(CLEAN)) throw new IllegalArgumentException(clean.path() + " is not a clean.* key");
        if (n > 0) counts.merge(clean.path().substring(CLEAN.length()), n, Integer::sum);
    }

    /**
     * Adds one residue line. A String argument is cut to a sane length, a key or a reason is kept, anything else is
     * written with {@code String.valueOf}. The same line is kept once.
     */
    public synchronized void residue(MessageKey key, Object... args) {
        var converted = new ArrayList<>();
        for (var arg : args) {
            switch (arg) {
                case MessageKey name -> converted.add(name);
                case Reason reason -> converted.add(reason);
                case String string -> converted.add(string.length() > ARGUMENT_LIMIT ? string.substring(0, ARGUMENT_LIMIT) + "..." : string);
                default -> converted.add(String.valueOf(arg));
            }
        }
        var line = text.apply(new Reason(key, converted));
        if (!residues.contains(line)) residues.add(line);
    }

    /** Records an error of one step as a residue; an interrupt is passed on to the thread. */
    public void failure(MessageKey step, Throwable thrown) {
        if (thrown instanceof InterruptedException) Thread.currentThread().interrupt();
        String message;
        try {
            message = thrown.getMessage();
        } catch (Throwable unreadable) {
            message = "the message cannot be read (" + unreadable.getClass().getName() + ")";
        }
        residue(MessageKey.RESIDUE_STEP_FAILED, step, thrown.getClass().getName() + (message == null ? "" : ": " + message));
    }

    /**
     * Runs one item of a step and records what it throws, so that the next item still runs.
     *
     * @return whether it finished without an exception
     */
    public boolean guard(MessageKey step, Attempt attempt) {
        try {
            attempt.run();
            return true;
        } catch (Throwable thrown) {
            failure(step, thrown);
            return false;
        }
    }

    public synchronized List<CleanCount> counts() {
        var list = new ArrayList<CleanCount>();
        counts.forEach((what, count) -> list.add(new CleanCount(what, count)));
        return list;
    }

    public synchronized List<String> residues() {
        return List.copyOf(residues);
    }
}
