package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.Tasks;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Finds the plugins that really use classes of another one. The JVM records, for every class loader, each class that the
 * loader resolved from another loader. So plugin B uses plugin A exactly when, for some class name of A, B's loader (or
 * B's library loader, or a child loader of B that the engine knows) has that class recorded and the class was defined by
 * A's loader or A's library loader. A copy that B holds itself (shaded) is defined by B's loader and does not count. The
 * names come from the {@link ClassIndex}, captured when the plugin was loaded, so the running jar is never read here and a
 * replaced jar changes nothing. The first class found is the evidence: one is proof enough.
 *
 * <p>Nothing is loaded, linked or initialised: {@link LoadedClasses#find} only reads what a loader has recorded, which the
 * JVM keeps in its own dictionary; it never runs plugin code and never waits for a class to be loaded, so a scan cannot
 * deadlock with the server. It still costs about a microsecond per name and loader, so a scan works in slices of about two
 * milliseconds (batches of a few hundred lookups), gives the thread back after each slice and each plugin, and at most
 * {@value #MAX_SCANS} scans run at the same time; the others wait in line, each holding no names until it starts. Library
 * loaders that the server made (their parent chain reaches no plugin loader) cannot have resolved a class of a plugin and are
 * not asked. Any thread; the work runs through {@link Tasks#async}.
 *
 * <p>Blind spots: classes reached only through {@code loadClass} without resolution; a loader that only a third-party
 * plugin created (a PlaceholderAPI expansion, say) unless the engine names it in {@link LoaderLookup#extra}, and then only
 * if {@link LoadedClasses} can ask it; and objects held through a third plugin's API (an economy service, say), which the
 * planner already reports as a risk of the target's services.
 */
public final class LoadedLinkage implements Linkage, AutoCloseable {
    /** Scans that run at once; each holds the inflated names of its target. */
    public static final int MAX_SCANS = 2;
    static final int BATCH = 256;
    static final long SLICE_NANOS = 2_000_000L;

    private final LoaderLookup loaders;
    private final LoadedClasses classes;
    private final ClassIndex index;
    private final Tasks tasks;
    private final Duration captureWait;
    private final Object lock = new Object();
    private final ArrayDeque<Job> waiting = new ArrayDeque<>();
    private final Set<CompletableFuture<LinkReport>> open = ConcurrentHashMap.newKeySet();
    private int running;
    private volatile boolean closed;

    public LoadedLinkage(LoaderLookup loaders, LoadedClasses classes, ClassIndex index, Tasks tasks) {
        this(loaders, classes, index, tasks, Duration.ofSeconds(5));
    }

    /**
     * @param captureWait how long a scan waits for a class index that is still being captured
     */
    LoadedLinkage(LoaderLookup loaders, LoadedClasses classes, ClassIndex index, Tasks tasks, Duration captureWait) {
        this.loaders = loaders;
        this.classes = classes;
        this.index = index;
        this.tasks = tasks;
        this.captureWait = captureWait;
    }

    private static final class Job {
        final CompletableFuture<LinkReport> future;
        final Runnable body;
        boolean started;

        Job(CompletableFuture<LinkReport> future, Runnable body) {
            this.future = future;
            this.body = body;
        }
    }

    /**
     * The report holds only ids and text. When the index of the target is still being captured, the scan waits for it, at
     * most five seconds. Without the internals, or without any class names of the target, the report has no users and one
     * risk line, and with names that are incomplete it has the users found and the risk line: the planner then follows only
     * what it knows. A target that has no loader (not loaded) has no users either.
     *
     * @param runningJar not read: the class names are those captured at load time
     */
    @Override
    public CompletableFuture<LinkReport> users(PluginInfo target, Path runningJar, Collection<PluginInfo> candidates) {
        var future = new CompletableFuture<LinkReport>();
        if (closed) {
            future.completeExceptionally(new CancellationException("PlugManX is disabled"));
            return future;
        }
        open.add(future);
        if (closed) {
            open.remove(future);
            future.completeExceptionally(new CancellationException("PlugManX is disabled"));
            return future.copy();
        }
        var job = new Job(future, () -> {
            try {
                start(future, target, candidates);
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        });
        future.whenComplete((report, error) -> {
            open.remove(future);
            release(job);
        });
        awaitCapture(target.id(), System.nanoTime() + captureWait.toNanos(), () -> {
            try {
                submit(job);
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        });
        return future.copy();
    }

    /** Runs {@code then} when no capture of the plugin is running any more, or when the time is up. */
    private void awaitCapture(PluginId id, long deadline, Runnable then) {
        var pending = index.pending(id);
        var remaining = deadline - System.nanoTime();
        if (pending.isDone() || remaining <= 0) {
            then.run();
            return;
        }
        pending.orTimeout(remaining, TimeUnit.NANOSECONDS).whenComplete((done, timeout) -> {
            if (timeout != null) then.run();
            else awaitCapture(id, deadline, then);
        });
    }

    /**
     * Completes every scan that has not finished with a cancellation, and refuses new ones. Call it when PlugManX is
     * disabled: a slice that was queued in the scheduler and is cancelled with the plugin would never complete its future.
     */
    @Override
    public void close() {
        closed = true;
        for (var future : List.copyOf(open)) future.completeExceptionally(new CancellationException("PlugManX is disabled"));
        synchronized (lock) {
            waiting.clear();
        }
    }

    /** Scans that hold a slot right now; for tests. */
    int activeScans() {
        synchronized (lock) {
            return running;
        }
    }

    private void submit(Job job) {
        synchronized (lock) {
            if (job.future.isDone()) return;
            if (running >= MAX_SCANS) {
                waiting.add(job);
                return;
            }
            running++;
            job.started = true;
        }
        launch(job);
    }

    private void release(Job job) {
        Job next = null;
        synchronized (lock) {
            waiting.remove(job);
            if (!job.started) return;
            job.started = false;
            next = waiting.poll();
            if (next == null) running--;
            else next.started = true;
        }
        if (next != null) launch(next);
    }

    private void launch(Job job) {
        try {
            tasks.async(job.body);
        } catch (Throwable e) {
            job.future.completeExceptionally(e);
        }
    }

    private void start(CompletableFuture<LinkReport> future, PluginInfo target, Collection<PluginInfo> candidates) {
        var name = target.id().name();
        if (!classes.available()) {
            future.complete(unknown(name, "ClassLoader.findLoadedClass is not reachable, users of " + name + " are not detected"));
            return;
        }
        var names = index.names(target.id());
        if (names.isEmpty()) {
            future.complete(unknown(name, "class names of " + name + " are not known, users are not detected"));
            return;
        }
        var targetLoader = loaders.loader(target.id()).orElse(null);
        if (targetLoader == null) {
            future.complete(new LinkReport(Map.of(), List.of()));
            return;
        }
        var targetLibraries = classes.libraries(targetLoader);
        var sorted = new ArrayList<String>();
        names.get().forEach(sorted::add);
        var users = candidatesOf(target, candidates, targetLoader, targetLibraries);
        var risks = index.complete(target.id()) ? List.<Reason>of()
            : List.of(unknownReason(name, "some class names of " + name + " could not be read, not all users are detected"));
        new Scan(future, sorted.toArray(String[]::new), targetLoader, targetLibraries, users, risks).run();
    }

    private List<Candidate> candidatesOf(PluginInfo target, Collection<PluginInfo> candidates, ClassLoader targetLoader,
                                         ClassLoader targetLibraries) {
        var found = new LinkedHashMap<PluginId, ClassLoader>();
        var pluginLoaders = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        pluginLoaders.add(targetLoader);
        for (var candidate : candidates) {
            if (candidate.id().equals(target.id())) continue;
            var loader = loaders.loader(candidate.id()).orElse(null);
            if (loader == null || loader == targetLoader || loader == targetLibraries) continue;
            found.put(candidate.id(), loader);
            pluginLoaders.add(loader);
        }
        var users = new ArrayList<Candidate>();
        found.forEach((id, loader) -> {
            var askable = new ArrayList<ClassLoader>();
            askable.add(loader);
            var libraries = classes.libraries(loader);
            if (libraries != null && libraries != loader && reachesAPluginLoader(libraries, pluginLoaders)) askable.add(libraries);
            for (var extra : loaders.extra(id)) {
                if (extra != null && askable.stream().noneMatch(known -> known == extra)) askable.add(extra);
            }
            users.add(new Candidate(id, askable.toArray(ClassLoader[]::new)));
        });
        return users;
    }

    /** A library loader that the server made has the server's loader as parent: it can never have resolved a plugin class. */
    private static boolean reachesAPluginLoader(ClassLoader loader, Set<ClassLoader> pluginLoaders) {
        for (var parent = loader.getParent(); parent != null; parent = parent.getParent()) {
            if (pluginLoaders.contains(parent)) return true;
        }
        return false;
    }

    /** Without its own line in the catalogue the class loader list line carries the reason. */
    private static Reason unknownReason(String name, String why) {
        return MessageKey.byPath("risk.linkage-unknown").map(key -> Reason.of(key, name, why))
            .orElseGet(() -> Reason.of(MessageKey.RISK_CLASS_LOADER_LIST, why));
    }

    private static LinkReport unknown(String name, String why) {
        return new LinkReport(Map.of(), List.of(unknownReason(name, why)));
    }

    private record Candidate(PluginId id, ClassLoader[] loaders) {
    }

    /** One scan, advanced slice by slice; each slice is one async task. */
    private final class Scan implements Runnable {
        private final CompletableFuture<LinkReport> done;
        private final String[] names;
        private final ClassLoader targetLoader;
        private final ClassLoader targetLibraries;
        private final List<Candidate> candidates;
        private final List<Reason> risks;
        private final Map<PluginId, Link> found = new LinkedHashMap<>();
        private int candidate;
        private int next;

        Scan(CompletableFuture<LinkReport> done, String[] names, ClassLoader targetLoader, ClassLoader targetLibraries,
             List<Candidate> candidates, List<Reason> risks) {
            this.done = done;
            this.names = names;
            this.targetLoader = targetLoader;
            this.targetLibraries = targetLibraries;
            this.candidates = candidates;
            this.risks = risks;
        }

        @Override
        public void run() {
            try {
                var deadline = System.nanoTime() + SLICE_NANOS;
                while (candidate < candidates.size() && !done.isDone()) {
                    var current = candidates.get(candidate);
                    String hit = null;
                    while (hit == null && next < names.length) {
                        var end = Math.min(next + BATCH, names.length);
                        for (; next < end && hit == null; next++) if (uses(current, names[next])) hit = names[next];
                        if (hit == null && next < names.length && System.nanoTime() > deadline) {
                            again();
                            return;
                        }
                    }
                    if (hit != null) found.put(current.id(), new Link(hit, true));
                    candidate++;
                    next = 0;
                    Thread.yield();
                    if (candidate < candidates.size() && System.nanoTime() > deadline) {
                        again();
                        return;
                    }
                }
                done.complete(new LinkReport(found, risks));
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        }

        private void again() {
            try {
                tasks.async(this);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        }

        private boolean uses(Candidate user, String name) {
            for (var loader : user.loaders()) {
                if (ofTarget(classes.find(loader, name))) return true;
            }
            return false;
        }

        /** Whether the class is one of the target: defined by its loader or by its library loader. */
        private boolean ofTarget(Class<?> found) {
            if (found == null) return false;
            var defining = found.getClassLoader();
            return defining != null && (defining == targetLoader || defining == targetLibraries);
        }
    }
}
