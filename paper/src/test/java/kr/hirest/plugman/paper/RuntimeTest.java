package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.command.Actor;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.Listener;
import kr.hirest.plugman.paper.ui.ScreenListener;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One enabled PlugManX on the real core, with a server of fakes: what it starts, and that its end leaves nothing. */
class RuntimeTest {
    @TempDir
    Path folder;

    /** A scheduler that a test turns by hand, like a server that is ticking or gone. */
    private static final class Turn implements PaperTasks.Host {
        final ConcurrentLinkedQueue<Runnable> main = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<Runnable> async = new ConcurrentLinkedQueue<>();
        final List<String> pausing = new CopyOnWriteArrayList<>();
        volatile boolean gone;

        @Override
        public ScheduledTask globalTick(Runnable r) {
            if (gone) throw new IllegalStateException("plugin is disabled");
            main.add(r);
            return null;
        }

        @Override
        public void async(Runnable r) {
            if (gone) throw new IllegalStateException("plugin is disabled");
            async.add(r);
        }

        @Override
        public void asyncLater(Duration delay, Runnable r) {
            if (gone) throw new IllegalStateException("plugin is disabled");
        }

        @Override
        public void onServerThread(Runnable r) {
            r.run();
        }

        @Override
        public void allowPausing(boolean allowed) {
            pausing.add(String.valueOf(allowed));
        }

        void run() throws InterruptedException {
            for (var i = 0; i < 200; i++) {
                var did = false;
                for (Runnable r; (r = async.poll()) != null; did = true) {
                    var job = r;
                    var worker = new Thread(job);
                    worker.start();
                    worker.join();
                }
                for (Runnable r; (r = main.poll()) != null; did = true) r.run();
                if (!did) return;
            }
            throw new AssertionError("does not settle");
        }
    }

    private final class Fake implements Runtime.Host {
        final Turn turn = new Turn();
        final PaperTasks tasks = new PaperTasks(turn);
        final List<String> log = new CopyOnWriteArrayList<>();
        final List<String> console = new CopyOnWriteArrayList<>();
        final List<Listener> registered = new ArrayList<>();
        final List<Plugin> plugins = new ArrayList<>(List.of(FakeMetaPlugins.plugin("PlugManX"), FakeMetaPlugins.plugin("Other")));
        SelfCheck check = new SelfCheck(true, List.of(), List.of(), "Test build");
        final Map<UUID, Player> online = new java.util.concurrent.ConcurrentHashMap<>();
        String failAt = "";
        volatile Runnable warm;
        private final ServerParts closed = new ClosedParts(Instant.EPOCH);

        void line(String text) {
            log.add(text);
            if (text.equals(failAt)) throw new IllegalStateException("boom at " + text);
        }

        @Override
        public PaperTasks tasks() {
            return tasks;
        }

        @Override
        public ServerParts parts(Runtime runtime) {
            line("parts");
            return new ServerParts() {
                @Override
                public JarInspector inspector() {
                    return closed.inspector();
                }

                @Override
                public Linkage linkage() {
                    return closed.linkage();
                }

                @Override
                public Engine engine() {
                    return closed.engine();
                }

                @Override
                public LeakProbe leakProbe() {
                    return closed.leakProbe();
                }

                @Override
                public Names names(Plugin plugin) {
                    return new Names(Set.of(), Set.of(), Set.of());
                }

                @Override
                public Map<PluginId, List<String>> commands() {
                    return Map.of(new PluginId("Other"), List.of("a", "b"));
                }

                @Override
                public Map<String, PluginId> commandOwners() {
                    return Map.of();
                }

                @Override
                public Instant loadedAt(PluginId id) {
                    return Instant.EPOCH;
                }

                @Override
                public void refresh(Collection<Plugin> plugins) {
                    log.add("refresh " + plugins.size());
                }

                @Override
                public List<Listener> listeners() {
                    return List.of(new Listener() {
                    }, new Listener() {
                    });
                }

                @Override
                public void start(Collection<Plugin> plugins) {
                    line("start " + plugins.size());
                }

                @Override
                public void warmUp(BooleanSupplier idle, Runnable plan) {
                    log.add("warm-up, idle " + idle.getAsBoolean());
                    warm = plan;
                }

                @Override
                public void close() {
                    log.add("parts closed, main " + tasks.onMain());
                }
            };
        }

        @Override
        public PaperPlatform.Server server() {
            line("server");
            return new PaperPlatform.Server() {
                @Override
                public List<Plugin> plugins() {
                    return plugins;
                }

                @Override
                public Path pluginsDirectory() {
                    return folder;
                }

                @Override
                public Optional<Path> updateDirectory() {
                    return Optional.empty();
                }

                @Override
                public Path dataDirectory() {
                    return folder.resolve("PlugManX");
                }

                @Override
                public String gameVersion() {
                    return "26.3";
                }

                @Override
                public String build() {
                    return "Test build";
                }

                @Override
                public boolean stopping() {
                    return false;
                }

                @Override
                public Optional<Player> player(UUID id) {
                    return Optional.ofNullable(online.get(id));
                }
            };
        }

        @Override
        public SelfCheck selfCheck() {
            return check;
        }

        @Override
        public void register(Listener listener) {
            line("register");
            registered.add(listener);
        }

        @Override
        public void unregisterAll() {
            log.add("unregistered");
            registered.clear();
        }

        @Override
        public String configTemplate() {
            try (var in = RuntimeTest.class.getResourceAsStream("/config.yml")) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public void console(Component line) {
            console.add(PlainTextComponentSerializer.plainText().serialize(line));
        }

        @Override
        public void resultLine(String line) {
            console.add(line);
        }

        @Override
        public void problem(String what, Throwable cause) {
            log.add("problem " + what + " " + cause);
        }
    }

    /** Plugins with the few facts the listing asks for. */
    private static final class FakeMetaPlugins {
        static Plugin plugin(String name) {
            var meta = FakePlugins.meta(name);
            var full = (io.papermc.paper.plugin.configuration.PluginMeta) java.lang.reflect.Proxy.newProxyInstance(RuntimeTest.class.getClassLoader(),
                new Class<?>[]{io.papermc.paper.plugin.configuration.PluginMeta.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getVersion" -> "1.2";
                    case "getAuthors" -> List.of("me");
                    case "getDescription" -> null;
                    case "getProvidedPlugins" -> List.of();
                    default -> method.invoke(meta, args);
                });
            return FakePlugins.plugin(full);
        }
    }

    private static Set<String> threads() {
        return Thread.getAllStackTraces().keySet().stream().map(Thread::getName).filter(name -> name.contains("PlugMan")).collect(Collectors.toSet());
    }

    private static final class Typed implements Actor {
        final List<String> lines = new CopyOnWriteArrayList<>();

        @Override
        public void send(Component line) {
            lines.add(PlainTextComponentSerializer.plainText().serialize(line));
        }

        @Override
        public boolean has(String permission) {
            return true;
        }

        @Override
        public boolean isConsole() {
            return true;
        }

        @Override
        public Optional<UUID> player() {
            return Optional.empty();
        }

        @Override
        public String name() {
            return "console";
        }
    }

    @Test
    void itStartsEverythingAndListsPlugins() throws Exception {
        var fake = new Fake();
        var runtime = new Runtime(fake);
        assertTrue(runtime.router().isEmpty());
        runtime.start();
        assertEquals(List.of("parts", "server", "register", "register", "register", "register", "start 2"), fake.log);
        fake.turn.run();
        assertTrue(fake.console.stream().anyMatch(line -> line.contains("Test build")), fake.console.toString());
        var typed = new Typed();
        runtime.router().orElseThrow().execute(typed, "plugman", new String[]{"list"});
        fake.turn.run();
        assertTrue(typed.lines.toString().contains("Other"), typed.lines.toString());
        runtime.close();
    }

    /** A player who has every permission and remembers what came. */
    private static Player online(UUID id, List<Object> seen) {
        return (Player) java.lang.reflect.Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) ->
            switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "Tester";
                case "hasPermission" -> true;
                case "showDialog" -> seen.add(args[0]);
                case "closeDialog" -> seen.add("close");
                case "sendMessage" -> seen.add(PlainTextComponentSerializer.plainText().serialize((Component) args[0]));
                case "hashCode" -> id.hashCode();
                case "equals" -> proxy == args[0];
                default -> throw new AssertionError(method.toString());
            });
    }

    private static net.minecraft.server.dialog.Dialog dialog(Object shown) {
        return io.papermc.paper.dialog.PaperDialog.bukkitToMinecraftHolder((io.papermc.paper.dialog.Dialog) shown).value();
    }

    private static void click(Fake fake, Player player, String key) {
        var connection = (io.papermc.paper.connection.PlayerGameConnection) java.lang.reflect.Proxy.newProxyInstance(RuntimeTest.class.getClassLoader(),
            new Class<?>[]{io.papermc.paper.connection.PlayerGameConnection.class}, (proxy, method, args) -> player);
        fake.registered.stream().filter(ScreenListener.class::isInstance).map(ScreenListener.class::cast).findFirst().orElseThrow()
            .onClick(new io.papermc.paper.event.player.PaperPlayerCustomClickEvent(net.kyori.adventure.key.Key.key(key), connection, new net.minecraft.nbt.CompoundTag()));
    }

    @Test
    void theScreensAreDialogsThatAnswerClicksAndCloseAtTheEnd() throws Exception {
        org.bukkit.craftbukkit.CraftRegistry.setMinecraftRegistry(kr.hirest.plugman.paper.registry.VanillaServer.get().access());
        var fake = new Fake();
        var runtime = new Runtime(fake);
        runtime.start();
        fake.turn.run();
        var id = new UUID(5, 6);
        var seen = new CopyOnWriteArrayList<Object>();
        var player = online(id, seen);
        fake.online.put(id, player);
        runtime.router().orElseThrow().execute(new SenderActor(player), "plugman", new String[]{"gui"});
        fake.turn.run();
        var list = (net.minecraft.server.dialog.MultiActionDialog) dialog(seen.getLast());
        assertEquals("플러그인 관리", list.common().title().getString());
        assertEquals(4, list.actions().size(), "search, refresh, two plugins");
        var other = (net.minecraft.server.dialog.action.CustomAll) list.actions().get(2).action().orElseThrow();
        click(fake, player, other.id().toString());
        fake.turn.run();
        assertEquals("Other", dialog(seen.getLast()).common().title().getString());
        assertEquals(2, seen.size());
        fake.turn.gone = true;
        runtime.close();
        assertEquals("close", seen.get(2), "at once, although no task is taken");
        assertTrue(seen.get(3).toString().contains("/plugman gui"), seen.toString());
        assertEquals(4, seen.size());
        assertEquals(List.of(), fake.log.stream().filter(line -> line.startsWith("problem")).toList());
    }

    @Test
    void aBuildThatIsNotVerifiedIsSaidOnTheConsoleWhileItRuns() throws Exception {
        var fake = new Fake();
        var runtime = new Runtime(fake);
        var fork = new ServerBuild("Fork 26.3-2500", false);
        runtime.report(fork);
        runtime.start();
        fake.turn.run();
        var before = fake.console.size();
        runtime.report(new ServerBuild("Fork 26.3-2500", true));
        assertEquals(before, fake.console.size());
        runtime.report(fork);
        assertEquals(before + 1, fake.console.size());
        assertTrue(fake.console.getLast().contains("Fork 26.3-2500") && fake.console.getLast().contains(ServerBuild.verifiedText()), fake.console.getLast());
        runtime.close();
    }

    @Test
    void theLinesAboutTheStepsFollowTheConfig() throws Exception {
        for (var on : List.of(false, true)) {
            var fake = new Fake();
            var data = folder.resolve("PlugManX");
            java.nio.file.Files.createDirectories(data);
            var config = data.resolve("config.yml");
            java.nio.file.Files.writeString(config, fake.configTemplate().replace("paperReloadDebug: false", "paperReloadDebug: " + on));
            var runtime = new Runtime(fake);
            assertEquals(false, runtime.debugging(), "before core is there");
            runtime.start();
            assertEquals(on, runtime.debugging());
            fake.turn.run();
            var before = fake.console.size();
            runtime.trace(kr.hirest.plugman.core.model.Reason.of(kr.hirest.plugman.core.model.MessageKey.DEBUG_STEP, "CLEAN/ui", "Other", "0.100"));
            assertEquals(before + 1, fake.console.size());
            assertTrue(fake.console.getLast().contains("CLEAN/ui") && fake.console.getLast().contains("0.100"));
            runtime.close();
            runtime.trace(kr.hirest.plugman.core.model.Reason.of(kr.hirest.plugman.core.model.MessageKey.DEBUG_STEP, "a", "b", "c"));
            assertEquals(false, runtime.debugging());
        }
    }

    @Test
    void theWarmUpBeginsOnceWhenTheStartIsOver() throws Exception {
        var fake = new Fake();
        var runtime = new Runtime(fake);
        runtime.start();
        assertEquals(0, fake.log.stream().filter(line -> line.startsWith("warm-up")).count());
        fake.turn.run();
        assertEquals(List.of("warm-up, idle true"), fake.log.stream().filter(line -> line.startsWith("warm-up")).toList());
        fake.warm.run();
        assertEquals("refresh 2", fake.log.getLast(), "what a plan asks the platform for");
        runtime.close();
    }

    @Test
    void afterItsEndCoreAnswersNothingMore() throws Exception {
        var fake = new Fake();
        var runtime = new Runtime(fake);
        runtime.start();
        fake.turn.run();
        var router = runtime.router().orElseThrow();
        var stopping = runtime.text(kr.hirest.plugman.core.model.Reason.of(kr.hirest.plugman.core.model.MessageKey.ERROR_STOPPING));
        runtime.close();
        var typed = new Typed();
        router.execute(typed, "plugman", new String[]{"list"});
        fake.turn.run();
        assertEquals(1, typed.lines.size(), typed.lines.toString());
        assertTrue(typed.lines.getFirst().contains(stopping), typed.lines.toString());
    }

    @Test
    void itsEndLeavesNothingAndItCanStartAgain() throws Exception {
        var before = threads();
        for (var round = 0; round < 3; round++) {
            var fake = new Fake();
            var runtime = new Runtime(fake);
            runtime.start();
            if (round > 0) fake.turn.run();
            fake.turn.gone = true;
            runtime.close();
            assertEquals(List.of(), fake.registered);
            assertTrue(runtime.router().isEmpty());
            assertEquals("true", fake.turn.pausing.isEmpty() ? "true" : fake.turn.pausing.getLast(), "the server may pause again");
            assertThrows(IllegalStateException.class, () -> fake.tasks.main(() -> {
            }));
            assertEquals(List.of(), fake.log.stream().filter(line -> line.startsWith("problem")).toList());
            assertTrue(fake.log.contains("parts closed, main false"));
            fake.turn.gone = false;
            fake.turn.run();
            var lines = fake.log.size();
            runtime.close();
            assertEquals(lines + 1, fake.log.size(), "a second end only unregisters again");
        }
        assertEquals(before, threads());
    }

    @Test
    void aStartThatFailsAnywhereLeavesNothing() {
        for (var line : List.of("parts", "server", "register", "start 2")) {
            var fake = new Fake();
            fake.failAt = line;
            var runtime = new Runtime(fake);
            var failed = assertThrows(IllegalStateException.class, runtime::start, line);
            assertEquals("boom at " + line, failed.getMessage());
            assertEquals(List.of(), fake.registered);
            assertTrue(runtime.router().isEmpty());
            assertEquals("unregistered", fake.log.getLast(), line);
            assertEquals(!line.equals("parts"), fake.log.contains("parts closed, main false"), line);
        }
    }

    @Test
    void aFailedSelfCheckIsSaidAndOperationsAreRefused() throws Exception {
        var fake = new Fake();
        fake.check = new SelfCheck(false, List.of("a.b#c"), List.of(), "Test build");
        var runtime = new Runtime(fake);
        runtime.start();
        fake.turn.run();
        assertTrue(fake.console.stream().anyMatch(line -> line.contains("a.b#c")), fake.console.toString());
        var typed = new Typed();
        runtime.router().orElseThrow().execute(typed, "plugman", new String[]{"reload", "Other"});
        fake.turn.run();
        assertTrue(fake.console.stream().anyMatch(line -> line.startsWith("PLUGMAN-RESULT") && line.contains("ok=false")), fake.console + " " + typed.lines);
        runtime.close();
    }

    @Test
    void pluginsAreDescribedAndPlugManXIsProtected() throws Exception {
        var fake = new Fake();
        var runtime = new Runtime(fake);
        var parts = fake.parts(runtime);
        var infos = new PaperPluginInfos(parts, () -> Set.of(new PluginId("other")), Set.of(new PluginId("PlugManX")), folder);
        var listed = infos.of(fake.plugins);
        assertEquals(List.of("PlugManX", "Other"), listed.stream().map(info -> info.id().name()).toList());
        assertTrue(listed.getFirst().isProtected(), "itself");
        assertTrue(listed.getLast().isProtected(), "by the config, whatever the case");
        assertFalse(new PaperPluginInfos(parts, Set::of, Set.of(), folder).of(fake.plugins).getLast().isProtected());
        assertEquals("1.2", listed.getLast().version());
        assertEquals("", listed.getLast().description());
        assertEquals(List.of("a", "b"), listed.getLast().commands());
        assertEquals(kr.hirest.plugman.core.model.PluginKind.PAPER, listed.getLast().kind());
        assertEquals(kr.hirest.plugman.core.model.PluginState.ENABLED, listed.getLast().state());
        assertEquals("Other.jar", listed.getLast().jar().getFileName().toString(), "never null");
        var platform = new PaperPlatform(fake.server(), parts, fake.check, fake.tasks, infos);
        fake.log.clear();
        assertEquals(2, platform.plugins().size());
        assertEquals(List.of(), fake.log, "a listing is light");
        assertEquals(2, platform.pluginsForPlan().size());
        assertEquals(List.of("refresh 2"), fake.log, "a plan takes the snapshots");
        assertEquals("Other", platform.plugin(new PluginId("OTHER")).orElseThrow().id().name());
        assertTrue(platform.plugin(new PluginId("None")).isEmpty());
        assertEquals(1, fake.log.size());
    }
}
