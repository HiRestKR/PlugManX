package kr.hirest.plugman.paper.registry;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.check.RegistryInternals;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.registry.RegistryRefusedException.Kind;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * {@code --force}: registers the entries of a plugin that do not exist yet, in the registries of the whitelist only and
 * only while nobody is connected. All entries of a load are registered or none; a failure leaves every registry as it
 * was. The entries stay until the server restarts; there is no way to take them out. Main thread.
 */
public final class ForcedRegistration {
    /** 05 U1. Everything else needs a restart. */
    static final Set<ResourceKey<? extends Registry<?>>> WHITELIST = Set.of(Registries.ENCHANTMENT, Registries.DAMAGE_TYPE,
        Registries.TRIM_MATERIAL, Registries.TRIM_PATTERN, Registries.BANNER_PATTERN, Registries.PAINTING_VARIANT,
        Registries.JUKEBOX_SONG, Registries.INSTRUMENT, Registries.DIALOG);
    /** How long open connections are waited for; a ping of a server list ends within it. */
    private static final int WAIT_MILLIS = 2000;
    private static final int LOOK_MILLIS = 20;

    private final RegistryInternals in;
    private final RegistryWriter writer;
    private final EncodedValues values;
    private final Supplier<Connections> connections;
    private final LoginHold logins;
    private final Lock write;
    private final IntConsumer sleep;
    private final DataProblem.Texts texts;

    ForcedRegistration(RegistryInternals in, RegistryWriter writer, EncodedValues values, Supplier<Connections> connections, LoginHold logins,
                       Lock write, IntConsumer sleep, DataProblem.Texts texts) {
        this.in = Objects.requireNonNull(in, "in");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.values = Objects.requireNonNull(values, "values");
        this.connections = Objects.requireNonNull(connections, "connections");
        this.logins = Objects.requireNonNull(logins, "logins");
        this.write = Objects.requireNonNull(write, "write");
        this.sleep = Objects.requireNonNull(sleep, "sleep");
        this.texts = Objects.requireNonNull(texts, "texts");
    }

    /**
     * @param logins registered as a listener by the caller
     * @param write  held during the write; its read side guards the readers on other threads
     */
    public static ForcedRegistration live(RegistryInternals in, LoginHold logins, Lock write, DataProblem.Texts texts) {
        return new ForcedRegistration(in, new RegistryWriter(in, ApiValues.live(in)), EncodedValues.live(), () -> Connections.now(in), logins, write,
            ForcedRegistration::sleep, texts);
    }

    /** @param missing entries that {@link RegistryCheck} did not find in the registries */
    List<FeatureFinding> register(PluginId id, List<Recording<?>> missing) throws RegistryRefusedException {
        var keys = RegistryCheck.labels(missing);
        if (!in.complete()) throw refused(Kind.UNAVAILABLE, keys, DataProblem.MEMBER_MISSING);
        for (var group : missing) whitelisted(group);
        for (var group : missing) writable(group);
        var held = logins.hold();
        try {
            var now = settled();
            if (!RegistrySync.policy().allows(now)) {
                throw refused(Kind.PLAYERS_ONLINE, keys, DataProblem.PLAYERS_ONLINE, String.valueOf(now.players()), String.valueOf(now.open() + now.pending()));
            }
            write(missing, keys);
        } finally {
            held.close();
        }
        return List.of(new FeatureFinding(id, Feature.REGISTRY, Support.FORCE_ONLY, texts.apply(DataProblem.FORCED, List.of(String.join(", ", keys)))));
    }

    /**
     * Waits on the main thread while there is a connection and no player: a ping ends on its network thread, a login
     * cannot go on without the main thread and is then refused. Nobody is there to notice the wait.
     */
    private Connections settled() {
        var now = connections.get();
        for (var waited = 0; waited < WAIT_MILLIS && now.players() == 0 && !RegistrySync.policy().allows(now); waited += LOOK_MILLIS) {
            sleep.accept(LOOK_MILLIS);
            now = connections.get();
        }
        return now;
    }

    private static void sleep(int millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void write(List<Recording<?>> missing, List<String> keys) throws RegistryRefusedException {
        write.lock();
        try {
            writer.write(missing);
        } catch (RegistryWriter.WriteFailed e) {
            throw new RegistryRefusedException(Kind.WRITE_FAILED, keys, e.getCause(), e.residues(), DataProblem.WRITE_FAILED, DataProblem.cause(e));
        } finally {
            write.unlock();
        }
    }

    private static void whitelisted(Recording<?> group) throws RegistryRefusedException {
        var key = group.registry().key();
        if (WHITELIST.contains(key)) return;
        var name = key.identifier().toString();
        throw refused(Kind.UNSUPPORTED_REGISTRY, List.of(name), DataProblem.UNSUPPORTED_REGISTRY, name);
    }

    private <M> void writable(Recording<M> group) throws RegistryRefusedException {
        var registry = group.registry();
        var name = registry.key().identifier().toString();
        if (!in.frozen(registry)) throw refused(Kind.UNAVAILABLE, List.of(name), DataProblem.REGISTRY_OPEN, name);
        for (var entry : group.entries()) {
            if (entry.value() == null) {
                throw new RegistryRefusedException(Kind.INVALID_VALUE, List.of(entry.label()), entry.problem(), DataProblem.NOT_BUILT, entry.label(), DataProblem.cause(entry.problem()));
            }
        }
        unique(group);
        for (var entry : group.entries()) {
            var reason = values.unsendable(group.codec(), entry.value());
            if (reason.isPresent()) throw refused(Kind.INVALID_VALUE, List.of(entry.label()), DataProblem.NOT_SENDABLE, entry.label(), reason.get());
        }
    }

    private static <M> void unique(Recording<M> group) throws RegistryRefusedException {
        var registry = group.registry();
        var keys = new HashSet<ResourceKey<M>>();
        Set<M> own = Collections.newSetFromMap(new IdentityHashMap<>());
        var twice = new ArrayList<String>();
        for (var entry : group.entries()) {
            var known = registry.containsKey(entry.key()) || registry.containsKey(entry.key().identifier()) || registry.getKey(entry.value()) != null;
            if (known || !keys.add(entry.key()) || !own.add(entry.value())) twice.add(entry.label());
        }
        if (!twice.isEmpty()) throw refused(Kind.DUPLICATE_KEY, twice, DataProblem.DUPLICATE_KEY, String.join(", ", twice));
    }

    private static RegistryRefusedException refused(Kind kind, List<String> keys, DataProblem problem, String... args) {
        return new RegistryRefusedException(kind, keys, null, problem, args);
    }
}
