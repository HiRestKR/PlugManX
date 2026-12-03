package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.engine.CleanNames;
import kr.hirest.plugman.paper.engine.LoadListener;
import kr.hirest.plugman.paper.link.ClassCandidates;
import kr.hirest.plugman.paper.link.ClassIndex;
import kr.hirest.plugman.paper.link.NameSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarFile;

/**
 * Class indexes, all captured off the main thread when a plugin was loaded: one with the libraries, for the question who
 * uses whom, and three with the plugin's own jar only, for the cleaners, which must never look at library classes: all its
 * class names, and the two small sets of {@link ClassCandidates} that the cleaners' loaded-class checks go over instead of
 * all names. A capture that the scheduler refuses is given up, so nobody waits for it. A candidate set is used only when
 * it is complete; all names are the fallback. Main thread for the events, any for the answers.
 */
final class NameIndexes implements LoadListener, CleanNames {
    private final ClassIndex all;
    private final ClassIndex own = new ClassIndex();
    private final ClassIndex events = new ClassIndex();
    private final ClassIndex goals = new ClassIndex();
    private final Tasks tasks;
    private final ClassCandidates.Outside outside;

    /**
     * @param outside the question about the classes that a goal of a plugin may extend, which the server holds
     */
    NameIndexes(ClassIndex all, Tasks tasks, ClassCandidates.Outside outside) {
        this.all = Objects.requireNonNull(all, "all");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.outside = Objects.requireNonNull(outside, "outside");
    }

    NameIndexes(ClassIndex all, Tasks tasks) {
        this(all, tasks, ClassCandidates.UNKNOWN);
    }

    @Override
    public void loaded(PluginId id, JarFile jar, List<String> jarClasses, List<ClassLoader> loaders) {
        NameSource read = sink -> jarClasses.forEach(name -> sink.accept(name.replace('.', '/') + ".class"));
        capture(id, read, jar, loaders);
    }

    /** A plugin that runs already, with the jar its loader has open. */
    void running(PluginId id, JarFile jar, List<ClassLoader> loaders) {
        capture(id, NameSource.of(jar), jar, loaders);
    }

    /** The plugin is gone. */
    void dropped(PluginId id) {
        all.drop(id);
        own.drop(id);
        events.drop(id);
        goals.drop(id);
    }

    /** The class names of the plugin's own jar; empty while they are not known. */
    Collection<String> names(PluginId id) {
        return list(own, id);
    }

    @Override
    public Collection<String> events(PluginId id) {
        return events.complete(id) ? list(events, id) : names(id);
    }

    @Override
    public Collection<String> goals(PluginId id) {
        return goals.complete(id) ? list(goals, id) : names(id);
    }

    private static Collection<String> list(ClassIndex index, PluginId id) {
        var out = new ArrayList<String>();
        index.names(id).ifPresent(names -> names.forEach(out::add));
        return out;
    }

    private void capture(PluginId id, NameSource jar, JarFile file, List<ClassLoader> loaders) {
        var libraries = ClassIndex.locations(loaders.stream().skip(1).toArray(ClassLoader[]::new));
        var first = own.begin(id);
        var second = all.begin(id);
        var third = events.begin(id);
        var fourth = goals.begin(id);
        try {
            tasks.async(() -> {
                own.capture(first, List.of(jar));
                var sources = new ArrayList<NameSource>(List.of(jar));
                for (var path : libraries) sources.add(source(path));
                all.capture(second, sources);
                candidates(file, third, fourth);
            });
        } catch (RuntimeException refused) {
            own.abandon(first);
            all.abandon(second);
            events.abandon(third);
            goals.abandon(fourth);
        }
    }

    /** Reads the jar once for both sets; a jar that cannot be read leaves both incomplete, so that the cleaners use all names. */
    private void candidates(JarFile file, ClassIndex.Capture forEvents, ClassIndex.Capture forGoals) {
        ClassCandidates.Found found = null;
        try {
            found = ClassCandidates.scan(file, outside);
        } catch (IOException | RuntimeException unreadable) {
            // the captures below end incomplete
        }
        events.capture(forEvents, List.of(names(found == null ? null : found.events())));
        goals.capture(forGoals, List.of(names(found == null ? null : found.goals())));
    }

    private static NameSource names(List<String> names) {
        return sink -> {
            if (names == null) throw new IOException("the classes of the jar could not be read");
            names.forEach(name -> sink.accept(name.replace('.', '/') + ".class"));
        };
    }

    private static NameSource source(Path path) {
        if (Files.isDirectory(path)) return NameSource.of(path);
        var file = path.toFile();
        return NameSource.of(path, file.length(), file.lastModified());
    }
}
