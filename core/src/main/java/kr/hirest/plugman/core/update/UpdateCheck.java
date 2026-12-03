package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.util.Hashes;

import java.nio.file.Files;
import java.time.Instant;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Looks up newer versions of plugins, only when {@link #check} is called, never in the background.
 *
 * <p>Threads: {@code check} returns at once; the hashing and the requests run on {@link kr.hirest.plugman.core.platform.Tasks#async}
 * and block there. One check at a time. Modrinth is asked about every plugin that is not excluded, by the SHA-512 of
 * its jar, 100 files to a request. Hangar is asked only about a plugin that Modrinth does not know (or could not
 * answer for) and that has a project in {@code updateCheck.hangar}. An excluded plugin is neither hashed nor sent.
 * Nothing leaves the server but hashes, a Hangar project name, loaders and the game version.
 */
public final class UpdateCheck implements AutoCloseable {
    /**
     * No check was started.
     */
    public static final class Unavailable extends IllegalStateException {
        public enum Why { BUSY, CLOSED }

        private final Why why;

        private Unavailable(Why why) {
            super(why == Why.BUSY ? "a check is running" : "closed");
            this.why = why;
        }

        public Why why() {
            return why;
        }
    }

    private static final int BATCH = 100;

    private final Platform platform;
    private final Supplier<ConfigValues.UpdateCheck> config;
    private final HttpSettings settings;
    private final Supplier<HttpClient> clients;
    private final HttpSession.Pause pause;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile HttpSession active;
    private volatile boolean closed;

    /**
     * @param config read at every check, so a reloaded config counts
     */
    public UpdateCheck(Platform platform, Supplier<ConfigValues.UpdateCheck> config, HttpSettings settings) {
        this(platform, config, settings, settings::newClient, null);
    }

    UpdateCheck(Platform platform, Supplier<ConfigValues.UpdateCheck> config, HttpSettings settings,
                Supplier<HttpClient> clients, HttpSession.Pause pause) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.config = Objects.requireNonNull(config, "config");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clients = Objects.requireNonNull(clients, "clients");
        this.pause = pause;
    }

    public boolean running() {
        return running.get();
    }

    public CompletableFuture<List<UpdateResult>> check(List<PluginInfo> plugins) {
        return check(plugins, reason -> {
        });
    }

    /**
     * @param plugins  a snapshot, taken by the caller on the main thread
     * @param progress gets {@code check.rate-limited} when a service asks to wait; called on the async thread
     * @return one result per plugin, in the order given; fails with {@link Unavailable} while another check runs and
     * after {@link #close}
     */
    public CompletableFuture<List<UpdateResult>> check(List<PluginInfo> plugins, Consumer<Reason> progress) {
        var snapshot = List.copyOf(plugins);
        if (closed) return CompletableFuture.failedFuture(new Unavailable(Unavailable.Why.CLOSED));
        if (!running.compareAndSet(false, true)) return CompletableFuture.failedFuture(new Unavailable(Unavailable.Why.BUSY));
        var done = new CompletableFuture<List<UpdateResult>>();
        try {
            platform.tasks().async(() -> execute(snapshot, progress, done));
        } catch (Throwable problem) {
            // the scheduler refuses once the plugin is disabled
            running.set(false);
            done.completeExceptionally(problem);
        }
        return done;
    }

    /**
     * Whatever happens, the flag is reset first and the future completes: whoever sees the result can start the next
     * check.
     */
    private void execute(List<PluginInfo> snapshot, Consumer<Reason> progress, CompletableFuture<List<UpdateResult>> done) {
        List<UpdateResult> results = null;
        Throwable failure = null;
        try {
            results = run(snapshot, progress);
        } catch (Throwable problem) {
            failure = problem;
        }
        running.set(false);
        if (failure != null) done.completeExceptionally(failure);
        else done.complete(results);
    }

    /**
     * Ends a running check: what it still has to ask comes out as ERROR.
     */
    @Override
    public void close() {
        closed = true;
        var session = active;
        if (session != null) session.cancel();
    }

    private List<UpdateResult> run(List<PluginInfo> plugins, Consumer<Reason> progress) {
        var values = config.get();
        var results = new UpdateResult[plugins.size()];
        var byHash = new LinkedHashMap<String, List<Integer>>();
        for (var i = 0; i < plugins.size(); i++) {
            var plugin = plugins.get(i);
            if (values.exclude().contains(plugin.id())) {
                results[i] = UpdateResult.excluded(plugin.id(), plugin.version());
                continue;
            }
            if (closed) {
                results[i] = UpdateResult.error(plugin.id(), plugin.version(), Reason.of(MessageKey.CHECK_CANCELLED));
                continue;
            }
            try {
                byHash.computeIfAbsent(Hashes.sha512(plugin.jar()), hash -> new ArrayList<>()).add(i);
            } catch (Throwable problem) {
                results[i] = UpdateResult.error(plugin.id(), plugin.version(), problem.toString());
            }
        }
        try (var session = new HttpSession(settings, clients, pause, progress)) {
            active = session;
            if (closed) session.cancel();
            modrinth(new ModrinthClient(session, settings), plugins, byHash, results);
            hangar(new HangarClient(session, settings), values, plugins, results);
        } finally {
            active = null;
        }
        return List.of(results);
    }

    private void modrinth(ModrinthClient client, List<PluginInfo> plugins, Map<String, List<Integer>> byHash, UpdateResult[] results) {
        var hashes = List.copyOf(byHash.keySet());
        for (var from = 0; from < hashes.size(); from += BATCH) {
            var batch = hashes.subList(from, Math.min(from + BATCH, hashes.size()));
            Map<String, ModrinthClient.Version> known;
            try {
                known = client.known(batch);
            } catch (CheckFailure e) {
                batch.forEach(hash -> byHash.get(hash).forEach(i -> results[i] = error(plugins.get(i), e)));
                continue;
            }
            var found = new ArrayList<String>();
            for (var hash : batch) {
                if (known.containsKey(hash)) found.add(hash);
                else byHash.get(hash).forEach(i -> results[i] = UpdateResult.unknown(plugins.get(i).id(), plugins.get(i).version()));
            }
            if (found.isEmpty()) continue;
            try {
                var latest = client.latest(found, platform.modrinthLoaders(), platform.gameVersion());
                found.forEach(hash -> byHash.get(hash).forEach(i ->
                    results[i] = UpdateDecisions.modrinth(plugins.get(i), hash, known.get(hash), Optional.ofNullable(latest.get(hash)))));
            } catch (CheckFailure e) {
                found.forEach(hash -> byHash.get(hash).forEach(i -> results[i] = error(plugins.get(i), e)));
            }
        }
    }

    private void hangar(HangarClient client, ConfigValues.UpdateCheck values, List<PluginInfo> plugins, UpdateResult[] results) {
        for (var i = 0; i < results.length; i++) {
            var before = results[i];
            var slug = values.hangar().get(plugins.get(i).id());
            var open = before.state() == UpdateResult.State.UNKNOWN || before.state() == UpdateResult.State.ERROR;
            if (slug == null || !open) continue;
            var plugin = plugins.get(i);
            try {
                var latest = client.latest(slug, platform.hangarPlatform(), platform.gameVersion());
                var decided = UpdateDecisions.hangar(plugin, latest.flatMap(version -> version.sha256()).flatMap(ignored -> sha256(plugin)), latest, jarTime(plugin));
                // an undecided Hangar answer does not hide the error that Modrinth gave
                if (decided.state() != UpdateResult.State.UNKNOWN || before.state() != UpdateResult.State.ERROR) results[i] = decided;
            } catch (CheckFailure e) {
                // Hangar not knowing the project changes nothing; another failure is news only when Modrinth had no answer either
                if (e.status() != 404 && before.state() == UpdateResult.State.UNKNOWN) results[i] = error(plugin, e);
            }
        }
    }

    /**
     * The hash is only needed when Hangar hosts the file, so a plugin that Hangar does not host is never read twice.
     */
    private static Optional<String> sha256(PluginInfo plugin) {
        try {
            return Optional.of(Hashes.sha256(plugin.jar()));
        } catch (Throwable problem) {
            return Optional.empty();
        }
    }

    private static Optional<Instant> jarTime(PluginInfo plugin) {
        try {
            return Optional.of(Files.getLastModifiedTime(plugin.jar()).toInstant());
        } catch (Throwable problem) {
            return Optional.empty();
        }
    }

    private static UpdateResult error(PluginInfo plugin, CheckFailure failure) {
        return UpdateResult.error(plugin.id(), plugin.version(), failure.argument());
    }
}
