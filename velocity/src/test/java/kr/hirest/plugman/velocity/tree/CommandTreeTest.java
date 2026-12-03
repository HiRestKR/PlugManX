package kr.hirest.plugman.velocity.tree;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.RootCommandNode;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.command.PlayerAvailableCommandsEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import kr.hirest.plugman.velocity.engine.CommandTrees;
import kr.hirest.plugman.velocity.engine.EngineFactory;
import kr.hirest.plugman.velocity.platform.ClassIndex;
import kr.hirest.plugman.velocity.platform.LoadingPlugin;
import kr.hirest.plugman.velocity.platform.PlatformParts;
import kr.hirest.plugman.velocity.platform.PluginInfos;
import kr.hirest.plugman.velocity.platform.ProxyPhase;
import kr.hirest.plugman.velocity.platform.VelocityTasks;
import kr.hirest.plugman.velocity.probe.HolderText;
import kr.hirest.plugman.velocity.testkit.Collect;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kept command lists and their resend, with the proxy's own packet, injector, event manager and command manager. */
class CommandTreeTest {
    private static final RegisteredServer SERVER = (RegisteredServer) Proxy.newProxyInstance(CommandTreeTest.class.getClassLoader(),
        new Class<?>[] {RegisteredServer.class}, (proxy, method, args) -> null);

    private final List<Throwable> failures = new CopyOnWriteArrayList<>();
    private final TreePlayers players = new TreePlayers();
    private ProxyWorld world;
    private VelocityTasks tasks;
    private CommandTreeResender resender;
    private ProxyWorld.Loaded plugman;

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
    }

    @BeforeEach
    void begin() throws Exception {
        world = ProxyWorld.create();
        tasks = new VelocityTasks(failures::add);
        assertTrue(CommandTreeResender.possible(world.internals));
        plugman = world.load("plugmanvelocity");
        use(Duration.ofSeconds(20));
    }

    @AfterEach
    void end() throws Exception {
        tasks.close(Duration.ofSeconds(5));
        players.close();
        world.close();
        assertEquals(List.of(), failures);
    }

    private void use(Duration limit) {
        resender = new CommandTreeResender(world.internals, world.commands, world.events, tasks, failures::add, limit);
        world.events.register(plugman.instance(), resender.cache());
    }

    private void command(String alias) {
        world.commands.register(world.commands.metaBuilder(alias).plugin(world.virtual).build(), (SimpleCommand) invocation -> {
        });
    }

    /** What the backend sends: two commands, one with an argument. */
    private static RootCommandNode<CommandSource> backend() {
        var root = new RootCommandNode<CommandSource>();
        root.addChild(LiteralArgumentBuilder.<CommandSource>literal("help")
            .then(RequiredArgumentBuilder.<CommandSource, String>argument("page", StringArgumentType.word()).executes(context -> 1)).executes(context -> 1).build());
        root.addChild(LiteralArgumentBuilder.<CommandSource>literal("spawn").executes(context -> 1).build());
        return root;
    }

    /** The backend's list arrives, as the proxy handles it: its own commands are added and the event is fired. */
    private void arrive(TreePlayers.Client client) throws Exception {
        var root = backend();
        world.internals.commands().inject(world.internals.commands().injector(world.commands), root, client.player());
        world.events.fire(new PlayerAvailableCommandsEvent(client.player(), root)).get(60, TimeUnit.SECONDS);
    }

    private TreePlayers.Client joined(ProtocolVersion version) throws Exception {
        var client = players.client(version);
        world.players.add(client.player());
        arrive(client);
        return client;
    }

    private CommandTrees.Sent resend() {
        return resender.resend(world.server);
    }

    private RootCommandNode<CommandSource> lastOf(TreePlayers.Client client) {
        return world.internals.commands().rootNode(client.written().getLast());
    }

    private static List<String> names(RootCommandNode<CommandSource> root) {
        var names = new ArrayList<String>();
        for (var child : root.getChildren()) names.add(child.getName());
        return TreePlayers.sorted(names);
    }

    @Test
    void aPlayerGetsTheBackendsCommandsAndTheProxysNewOnes() throws Exception {
        command("old");
        var client = joined(ProtocolVersion.MAXIMUM_VERSION);
        world.commands.unregister("old");
        command("fresh");
        assertEquals(new CommandTrees.Sent(1, 0), resend());
        assertEquals(List.of("fresh", "help", "spawn"), names(lastOf(client)));
        assertNotNull(lastOf(client).getChild("help").getChild("page"), "with its arguments");
        assertEquals(List.of("tree-event-loop"), client.threads(), "one write, on the event loop");

        command("more");
        assertEquals(new CommandTrees.Sent(1, 0), resend(), "the kept list stays good");
        assertEquals(List.of("fresh", "help", "more", "spawn"), names(lastOf(client)));
        assertEquals(2, client.written().size());
    }

    @Test
    void otherPluginsSeeTheListAndMayChangeItAndItIsNotTakenForANewOne() throws Exception {
        var client = joined(ProtocolVersion.MAXIMUM_VERSION);
        var seen = new AtomicInteger();
        var other = world.load("other");
        world.events.register(other.instance(), PlayerAvailableCommandsEvent.class, event -> {
            seen.incrementAndGet();
            event.getRootNode().removeChildByName("spawn");
        });
        assertEquals(1, resend().resent());
        assertEquals(1, seen.get());
        assertEquals(List.of("help"), names(lastOf(client)));
        world.events.unregisterListeners(other.instance());
        assertEquals(1, resend().resent());
        assertEquals(List.of("help", "spawn"), names(lastOf(client)), "what was removed for one resend is kept");
    }

    @Test
    void whoIsNotPlayingOrHasNoListIsSkipped() throws Exception {
        var config = joined(ProtocolVersion.MAXIMUM_VERSION);
        config.state("CONFIG");
        var none = players.client(ProtocolVersion.MAXIMUM_VERSION);
        world.players.add(none.player());
        var elsewhere = joined(ProtocolVersion.MAXIMUM_VERSION);
        elsewhere.server();
        var switching = joined(ProtocolVersion.MAXIMUM_VERSION);
        world.events.fire(new ServerConnectedEvent(switching.player(), SERVER, null)).get(60, TimeUnit.SECONDS);
        var fine = joined(ProtocolVersion.MAXIMUM_VERSION);

        assertEquals(new CommandTrees.Sent(1, 4), resend());
        for (var client : List.of(config, none, elsewhere, switching)) assertEquals(0, client.written().size());
        assertEquals(1, fine.written().size());
        arrive(switching);
        assertEquals(2, resend().resent(), "with the new server comes a new list");
    }

    @Test
    void aListThatGotOldWhileItWasMadeIsNotSent() throws Exception {
        var client = joined(ProtocolVersion.MAXIMUM_VERSION);
        var other = world.load("other");
        world.events.register(other.instance(), PlayerAvailableCommandsEvent.class, event -> resender.cache().onSwitch(new ServerConnectedEvent(client.player(), SERVER, null)));
        assertEquals(new CommandTrees.Sent(0, 1), resend());
        assertEquals(0, client.written().size());
    }

    @Test
    void aPlayerWhoEntersTheConfigurationMeanwhileIsNotWrittenTo() throws Exception {
        var client = joined(ProtocolVersion.MAXIMUM_VERSION);
        var other = world.load("other");
        world.events.register(other.instance(), PlayerAvailableCommandsEvent.class, event -> {
            try {
                client.state("CONFIG");
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        assertEquals(new CommandTrees.Sent(0, 1), resend());
        assertEquals(0, client.written().size());
    }

    @Test
    void aListenerThatHangsCostsTheTimeLimitAndThePlayerKeepsTheOldList() throws Exception {
        world.events.unregisterListeners(plugman.instance());
        use(Duration.ofSeconds(1));
        var client = joined(ProtocolVersion.MAXIMUM_VERSION);
        var go = new java.util.concurrent.CountDownLatch(1);
        var other = world.load("other");
        world.events.register(other.instance(), PlayerAvailableCommandsEvent.class, event -> {
            try {
                go.await(120, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        var begin = System.nanoTime();
        assertEquals(new CommandTrees.Sent(0, 1), resend());
        assertTrue(System.nanoTime() - begin < 50_000_000_000L, "the resend waited for the blocked listener");
        assertEquals(1, failures.size(), failures.toString());
        failures.clear();
        world.events.unregisterListeners(other.instance());
        go.countDown();
        var tries = 0;
        while (resend().resent() == 0 && tries++ < 20) Thread.sleep(50);
        failures.clear();
        tasks.async(() -> {
        });
        Thread.sleep(300);
        assertEquals(1, client.written().size(), "the late list is not sent after the newer one");
    }

    @Test
    void manyPlayersAllGetTheirs() throws Exception {
        var clients = new ArrayList<TreePlayers.Client>();
        for (var i = 0; i < 60; i++) clients.add(joined(ProtocolVersion.MAXIMUM_VERSION));
        assertEquals(new CommandTrees.Sent(60, 0), resend());
        for (var client : clients) assertEquals(1, client.written().size());
    }

    @Test
    void clientsThatDoNotKnowTheCallbackCommandDoNotGetIt() throws Exception {
        command("velocity:callback");
        var old = joined(ProtocolVersion.MINECRAFT_1_21_4);
        var fresh = joined(ProtocolVersion.MAXIMUM_VERSION);
        assertEquals(2, resend().resent());
        assertNull(lastOf(old).getChild("velocity:callback"));
        assertNotNull(lastOf(fresh).getChild("velocity:callback"));
    }

    @Test
    void aDisconnectForgetsThePlayer() throws Exception {
        var client = joined(ProtocolVersion.MAXIMUM_VERSION);
        assertEquals(1, resender.cache().size());
        world.events.fire(new DisconnectEvent(client.player(), DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN)).get(60, TimeUnit.SECONDS);
        assertEquals(0, resender.cache().size());
        assertEquals(new CommandTrees.Sent(0, 1), resend());
    }

    @Test
    void theEventsOwnListIsNotChanged() throws Exception {
        command("old");
        var client = players.client(ProtocolVersion.MAXIMUM_VERSION);
        var root = backend();
        world.internals.commands().inject(world.internals.commands().injector(world.commands), root, client.player());
        world.events.fire(new PlayerAvailableCommandsEvent(client.player(), root)).get(60, TimeUnit.SECONDS);
        assertEquals(List.of("help", "old", "spawn"), names(root));
    }

    private WeakReference<ClassLoader> keptWithACommandOf(String id) throws Exception {
        var plugin = world.load(id);
        world.call(plugin, "brigadier", true, "ofplugin");
        joined(ProtocolVersion.MAXIMUM_VERSION);
        var loader = new WeakReference<>(plugin.instance().getClass().getClassLoader());
        world.commands.unregister("ofplugin");
        world.events.unregisterListeners(plugin.container());
        world.internals.plugins().pluginInstances(world.plugins).remove(plugin.instance());
        world.internals.plugins().plugins(world.plugins).remove(plugin.container());
        world.internals.plugins().pluginsById(world.plugins).remove(id);
        kr.hirest.plugman.velocity.clean.Cleaners.create(world.internals, world.server).caches().purge(loader.get(), null, ProxyWorld.log());
        ((java.io.Closeable) loader.get()).close();
        return loader;
    }

    @Test
    void aKeptListHoldsNoPlugin() throws Exception {
        var loader = keptWithACommandOf("owner");
        assertTrue(Collect.awaitCleared(Duration.ofSeconds(60), loader));
        assertEquals(1, resender.cache().size());
        assertEquals(1, resend().resent());
    }

    private PlatformParts parts() {
        return EngineFactory.create(world.server, world.internals, tasks, Path.of("plugins"), new PluginInfos(world.plugins, world.commands, List::of,
            Path.of("proxy.jar"), Instant.EPOCH), new ClassIndex(), () -> ProxyPhase.RUNNING, new LoadingPlugin(), reason -> "", line -> {
            }, () -> false, line -> {
            });
    }

    @Test
    void itIsOffUnlessThePropertySaysOtherwise() {
        assertFalse(CommandTreeResender.enabled());
        try {
            assertTrue(parts().listener().isEmpty());
            System.setProperty(CommandTreeResender.PROPERTY, "true");
            assertTrue(CommandTreeResender.enabled());
            assertTrue(parts().listener().orElseThrow() instanceof CommandTreeCache);
            System.setProperty(CommandTreeResender.PROPERTY, "no");
            assertFalse(CommandTreeResender.enabled());
        } finally {
            System.clearProperty(CommandTreeResender.PROPERTY);
            HolderText.catalogue(null);
        }
    }
}
