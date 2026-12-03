package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.platform.StepRecorder;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Reloads the data of the server for {@code --data}. */
public interface DataReloader {
    /**
     * Main thread. Fails by completing the future exceptionally.
     *
     * @param reloadedJars jars that plugins of the operation ran from and no loaded plugin runs from now
     */
    CompletableFuture<List<CleanCount>> reload(StepRecorder rec, Collection<Path> reloadedJars);

    /** Main thread: a plugin that ran from this jar is being taken down. Called before its file may be deleted; must not throw. */
    default void takenDown(Path jar) {
    }

    /** True when the last reload went through, so every player has the commands. */
    boolean resentByServer();
}
