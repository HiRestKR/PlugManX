package kr.hirest.plugman.paper.command;

import io.papermc.paper.plugin.configuration.PluginMeta;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Runs the command code of a reload again and again against a tree and a help map that are made here, as big as a
 * server's, so that it is compiled before the main thread needs it. The tree has a target that owns commands and
 * thousands of nodes of others; every round takes the target out, puts it in through both phases and undoes a failed
 * load, as {@link CommandRehearsal} does, then makes the help topics of {@link HelpRehearsal}. Nothing of the server is
 * read or changed, no main thread is needed, and the filler is made once, by the first call. One call at a time.
 */
public final class CommandPrewarm {
    private RehearsalFiller filler;

    /**
     * @param meta   of a plugin that is not loaded
     * @param rounds at most this many rounds
     * @param budget at most about this many nanoseconds: a round that has begun is finished
     * @param stop   asked before every round; true ends the run
     * @return how many rounds were finished
     */
    public int run(PluginMeta meta, int rounds, long budget, BooleanSupplier stop) {
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(stop, "stop");
        if (filler == null) filler = RehearsalFiller.make();
        var begin = System.nanoTime();
        var done = 0;
        while (done < rounds && !stop.getAsBoolean() && System.nanoTime() - begin < budget) {
            CommandRehearsal.run(meta, filler);
            HelpRehearsal.run(meta);
            done++;
        }
        return done;
    }

    /** The nodes of the filler; for tests. Zero before the first run. */
    int fillerNodes() {
        return filler == null ? 0 : filler.nodes();
    }
}
