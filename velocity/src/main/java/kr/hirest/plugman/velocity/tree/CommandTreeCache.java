package kr.hirest.plugman.velocity.tree;

import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.PlayerAvailableCommandsEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Keeps, for each player, the commands that the backend gave it. The proxy adds its own to that list and sends it on, and
 * keeps nothing; only the backend could give it again. The list is packed inside the event, while nobody else changes it and
 * before the proxy sends it, without the proxy's own aliases. A backend command that a proxy alias hid is lost with it until
 * the next change of the server.
 *
 * <p>A generation number per player goes up with every list and every change of the server: a list that was made for an
 * older one is never sent. Bytes only; players and server connections are held weakly. Any thread.
 */
public final class CommandTreeCache {
    static final String CALLBACK = "velocity:callback";

    /** @param generation see {@link #current} */
    record Kept(byte[] tree, ProtocolVersion version, WeakReference<ServerConnection> server, long generation) {
        /** Whether the player is still on the server that gave the list. */
        boolean of(Player player) {
            var connection = player.getCurrentServer().orElse(null);
            return connection != null && server.refersTo(connection);
        }
    }

    private static final class State {
        private long generation;
        private Kept kept;
    }

    private final CommandManager manager;
    private final TreeCodec codec;
    private final Consumer<Throwable> failures;
    private final Map<Player, State> states = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<PlayerAvailableCommandsEvent> own = ConcurrentHashMap.newKeySet();

    CommandTreeCache(CommandManager manager, TreeCodec codec, Consumer<Throwable> failures) {
        this.manager = Objects.requireNonNull(manager, "manager");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.failures = Objects.requireNonNull(failures, "failures");
    }

    @Subscribe(order = PostOrder.LAST)
    public void onTree(PlayerAvailableCommandsEvent event) {
        if (own.contains(event)) return;
        var player = event.getPlayer();
        var generation = next(player);
        try {
            var version = player.getProtocolVersion();
            var tree = codec.pack(withoutProxyCommands(event.getRootNode()), version);
            var kept = new Kept(tree, version, new WeakReference<>(player.getCurrentServer().orElse(null)), generation);
            synchronized (states) {
                var state = states.get(player);
                if (state != null && state.generation == generation) state.kept = kept;
            }
        } catch (Throwable thrown) {
            failures.accept(thrown);
        }
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onSwitch(ServerConnectedEvent event) {
        next(event.getPlayer());
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        states.remove(event.getPlayer());
    }

    /** What the player got last; empty when there is nothing that fits. */
    Optional<Kept> kept(Player player) {
        synchronized (states) {
            var state = states.get(player);
            return state == null ? Optional.empty() : Optional.ofNullable(state.kept);
        }
    }

    /** Whether nothing newer came since {@code kept} was made. */
    boolean current(Player player, Kept kept) {
        synchronized (states) {
            var state = states.get(player);
            return state != null && state.generation == kept.generation();
        }
    }

    /** An event that PlugManX fires itself, so its list, which came from here, is not taken for a new one. */
    void own(PlayerAvailableCommandsEvent event, boolean running) {
        if (running) own.add(event);
        else own.remove(event);
    }

    int size() {
        return states.size();
    }

    private long next(Player player) {
        synchronized (states) {
            var state = states.computeIfAbsent(player, key -> new State());
            state.kept = null;
            return ++state.generation;
        }
    }

    /** A new root with the same nodes; the root of the event is not changed. */
    @SuppressWarnings("unchecked")
    private RootCommandNode<CommandSource> withoutProxyCommands(RootCommandNode<?> sent) {
        var root = new RootCommandNode<CommandSource>();
        var aliases = Set.copyOf(manager.getAliases());
        for (var child : sent.getChildren()) {
            if (!aliases.contains(child.getName()) && !child.getName().equals(CALLBACK)) root.addChild((CommandNode<CommandSource>) child);
        }
        return root;
    }
}
