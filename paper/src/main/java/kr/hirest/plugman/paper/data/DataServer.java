package kr.hirest.plugman.paper.data;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** The parts of the server that a data reload changes. {@link LiveDataServer} is the only form that touches it. Main thread. */
interface DataServer {
    /** The live command tree; a reload that went through has made a new one. Compared by identity. */
    Object commands();

    /** False while a reload is under way, and after a failed one: new commands then go to a tree nobody uses. */
    boolean registrarUsesLiveCommands();

    /** The registrar's build context and validity, for {@link #repair}. */
    Object registrar();

    /** Points the registrar at the live command tree again, with the given context and validity. */
    void repair(Object registrar);

    /** Sets only the validity of the registrar back. */
    void validity(Object registrar);

    /** The selected packs, for {@link #select}. */
    Collection<String> selected();

    /** Lets every source and plugin name its packs again, and says which packs the reload takes. */
    List<String> discover();

    /** Puts the selection back. */
    void select(Collection<String> packs);

    /** Starts the server's reload. The future is the server's own; nothing but it says that the reload has ended. */
    CompletableFuture<Void> reload(Collection<String> packs);

    /**
     * Runs the tasks of the main thread until the reload has ended. Tasks of others run inside, so anything they throw
     * comes out of here while the reload goes on.
     */
    void await(CompletableFuture<?> reload);

    /**
     * What is left to do of a reload that failed after the new data was in place: commands of the plugins whose turn had
     * not come, the help map, the event. Each part runs even when another one fails.
     *
     * @return what failed
     */
    List<String> finishFailedTail();
}
