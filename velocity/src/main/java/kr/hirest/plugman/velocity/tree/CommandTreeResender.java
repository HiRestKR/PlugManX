package kr.hirest.plugman.velocity.tree;

import com.mojang.brigadier.tree.RootCommandNode;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.command.PlayerAvailableCommandsEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.engine.CommandTrees;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Gives players a new command list: what the backend gave them ({@link CommandTreeCache}) plus what the proxy has now, built
 * and shown to the plugins as the proxy does it. Off unless {@link #enabled()}. The work is done on async threads, at most
 * {@value #AT_ONCE} players at once; on a player's event loop there is only the last check and the write. A player without a
 * kept list, in another state than PLAY, on another server than the list is from, or with a newer list, is skipped. Engine
 * thread, which waits with a bound; who is not done by then counts as skipped and gets nothing
 * later either, because a later operation may have sent a newer list.
 */
public final class CommandTreeResender implements CommandTrees {
    /** Whether it is on without the system property. */
    static final boolean ENABLED_BY_DEFAULT = false;
    static final String PROPERTY = "plugmanx.velocity.commandTrees";
    private static final int AT_ONCE = 16;
    private static final String P = "com.velocitypowered.proxy.";
    private static final Set<String> NEEDED = Set.of(P + "command.VelocityCommandManager#getInjector", P + "command.CommandGraphInjector#inject",
        P + "protocol.packet.AvailableCommandsPacket#<init>", P + "protocol.packet.AvailableCommandsPacket#rootNode",
        P + "protocol.packet.AvailableCommandsPacket#encode", P + "protocol.packet.AvailableCommandsPacket#decode",
        P + "protocol.ProtocolUtils$Direction#CLIENTBOUND", P + "config.VelocityConfiguration#isAnnounceProxyCommands",
        P + "connection.client.ConnectedPlayer#getConnection", P + "connection.MinecraftConnection#eventLoop",
        P + "connection.MinecraftConnection#write", P + "connection.MinecraftConnection#isClosed", P + "connection.MinecraftConnection#getState",
        "io.netty.buffer.Unpooled#buffer", "io.netty.buffer.Unpooled#wrappedBuffer", "io.netty.buffer.ByteBuf#readableBytes", "io.netty.buffer.ByteBuf#readBytes");

    /** One player's list. Whoever takes it, the write or the end of the wait, decides; the other does nothing. */
    private static final class Job extends CompletableFuture<Boolean> {
        private final AtomicBoolean taken = new AtomicBoolean();
    }

    private final VelocityInternals internals;
    private final CommandManager manager;
    private final EventManager events;
    private final Tasks tasks;
    private final TreeCodec codec;
    private final CommandTreeCache cache;
    private final Consumer<Throwable> failures;
    private final Duration limit;

    CommandTreeResender(VelocityInternals internals, CommandManager manager, EventManager events, Tasks tasks, Consumer<Throwable> failures, Duration limit) {
        this.internals = Objects.requireNonNull(internals, "internals");
        this.manager = Objects.requireNonNull(manager, "manager");
        this.events = Objects.requireNonNull(events, "events");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.failures = Objects.requireNonNull(failures, "failures");
        this.limit = Objects.requireNonNull(limit, "limit");
        codec = new TreeCodec(internals.commands());
        cache = new CommandTreeCache(manager, codec, failures);
    }

    /** Whether command lists are kept and sent again: the system property, or the default. */
    public static boolean enabled() {
        var set = System.getProperty(PROPERTY);
        return set == null ? ENABLED_BY_DEFAULT : Boolean.parseBoolean(set);
    }

    /** Whether this proxy has every member that is needed. */
    public static boolean possible(VelocityInternals internals) {
        return internals.absentOptional().stream().noneMatch(NEEDED::contains);
    }

    public static CommandTreeResender create(VelocityInternals internals, ProxyServer server, Tasks tasks, Consumer<Throwable> failures) {
        return new CommandTreeResender(internals, server.getCommandManager(), server.getEventManager(), tasks, failures, Duration.ofSeconds(5));
    }

    /** The listener that keeps the lists; PlugManX registers it as its own. */
    public CommandTreeCache cache() {
        return cache;
    }

    @Override
    public Sent resend(ProxyServer server) {
        if (!announced(server)) return new Sent(0, 0);
        var everyone = new ArrayList<>(server.getAllPlayers());
        var deadline = System.nanoTime() + limit.toNanos();
        var slots = new Semaphore(AT_ONCE);
        var work = new ArrayList<Job>();
        try {
            for (var player : everyone) {
                var kept = cache.kept(player).orElse(null);
                if (kept == null || !kept.of(player) || !playing(player)) continue;
                if (!slots.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) break;
                var sent = new Job();
                sent.whenComplete((done, thrown) -> slots.release());
                work.add(sent);
                tasks.async(() -> send(player, kept, sent));
            }
            CompletableFuture.allOf(work.toArray(CompletableFuture[]::new)).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            failures.accept(late);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception failed) {
            failures.accept(failed);
        }
        for (var job : work) if (job.taken.compareAndSet(false, true)) job.complete(false);
        var resent = (int) work.stream().filter(sent -> sent.isDone() && !sent.isCompletedExceptionally() && sent.getNow(false)).count();
        return new Sent(resent, everyone.size() - resent);
    }

    private void send(Player player, CommandTreeCache.Kept kept, Job sent) {
        try {
            var root = codec.unpack(kept.tree(), kept.version());
            internals.commands().inject(internals.commands().injector(manager), root, player);
            if (kept.version().lessThan(ProtocolVersion.MINECRAFT_1_21_6)) root.removeChildByName(CommandTreeCache.CALLBACK);
            var event = new PlayerAvailableCommandsEvent(player, root);
            cache.own(event, true);
            events.fire(event).whenComplete((done, thrown) -> {
                cache.own(event, false);
                if (thrown != null) sent.completeExceptionally(thrown);
                else write(player, kept, root, sent);
            });
        } catch (Throwable thrown) {
            failures.accept(thrown);
            sent.complete(false);
        }
    }

    private void write(Player player, CommandTreeCache.Kept kept, RootCommandNode<CommandSource> root,
                       Job sent) {
        try {
            var connection = internals.players().connection(player);
            internals.players().eventLoop(connection).execute(() -> {
                try {
                    var fits = cache.current(player, kept) && kept.of(player) && playing(player);
                    if (!sent.taken.compareAndSet(false, true)) return;
                    if (fits) internals.players().write(connection, codec.packet(root));
                    sent.complete(fits);
                } catch (Throwable thrown) {
                    failures.accept(thrown);
                    sent.complete(false);
                }
            });
        } catch (Throwable thrown) {
            failures.accept(thrown);
            sent.complete(false);
        }
    }

    private boolean playing(Player player) {
        var connection = internals.players().connection(player);
        return !internals.players().isClosed(connection) && internals.players().state(connection) instanceof Enum<?> state && state.name().equals("PLAY");
    }

    private boolean announced(ProxyServer server) {
        var configuration = server.getConfiguration();
        return configuration == null || internals.commands().announceProxyCommands(configuration);
    }
}
