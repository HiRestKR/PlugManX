package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.bootstrap.PluginBootstrapContextImpl;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.dependency.DependencyContextHolder;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.type.PluginFileType;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.Left;
import org.bukkit.event.HandlerList;
import io.papermc.paper.plugin.lifecycle.event.types.MonitorableLifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import org.bukkit.plugin.messaging.StandardMessenger;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import org.bukkit.scheduler.BukkitScheduler;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.event.Listener;
import org.bukkit.event.EventPriority;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.clean.CleanRun;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.clean.ResidualDisable;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import kr.hirest.plugman.paper.lifecycle.WindowEvents;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads in two phases (K30) of several plugins at once, over the real activator, marks, windows and unloader: what
 * belongs to whom, who may depend on whom, and that nothing that was only begun stays.
 */
class StagedLoadTest {
    /** A plugin whose code the test writes. */
    private final class Member {
        final String name;
        final Permission declared;
        final PluginMeta meta;
        final Plugin plugin;
        Set<PluginId> required = Set.of();
        Runnable onLoad = () -> {
        };
        Runnable onEnable = () -> {
        };
        boolean enabled;

        Member(String name) {
            this.name = name;
            declared = new Permission(name.toLowerCase() + ".declared");
            meta = LoadRig.withVersion(FakePlugins.meta(name, declared));
            plugin = (Plugin) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getName", "toString" -> name;
                case "getPluginMeta" -> meta;
                case "isEnabled" -> enabled;
                case "getLogger" -> Logger.getAnonymousLogger();
                case "onLoad" -> {
                    log.add("onLoad " + name);
                    onLoad.run();
                    yield null;
                }
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> throw new UnsupportedOperationException(method.toString());
            });
        }

        PluginId id() {
            return new PluginId(name);
        }

        @SuppressWarnings("unchecked")
        PaperPreparedJar prepared() throws IOException {
            var file = folder.resolve(name + jars.size() + ".jar");
            try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                zip.putNextEntry(new ZipEntry("a.txt"));
            }
            var open = new JarFile(file.toFile());
            jars.add(open);
            var provider = (PluginProvider<Plugin>) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PluginProvider.class, DependencyContextHolder.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getMeta" -> meta;
                    case "createInstance" -> plugin;
                    case "validateDependencies" -> List.of();
                    case "setContext" -> null;
                    default -> throw new UnsupportedOperationException(method.toString());
                });
            var descriptor = new JarDescriptor(id(), "1", PluginKind.PAPER, required, Set.of(), Set.of(), Set.of(), "tp.Main", 69);
            return new PaperPreparedJar(file, descriptor, new PaperPreparedJar.Contents(PluginFileType.PAPER, file, open, meta,
                new Providers(provider, (PluginProvider<PluginBootstrap>) null, null), List.of("tp.Main")));
        }
    }

    /** Lists, permissions and recipes of a server. */
    private final class Server implements LoadServer {
        final Map<String, Permission> permissions = new LinkedHashMap<>();
        final List<Object> recipes = new ArrayList<>();
        Object table = new Object();

        @Override
        public Plugin plugin(String name) {
            for (var listed : rig.plugins) if (listed.getName().equalsIgnoreCase(name)) return listed;
            return null;
        }

        @Override
        public void register(Providers providers) {
        }

        @Override
        public io.papermc.paper.plugin.provider.entrypoint.DependencyContext bootstrapTree(Providers providers) {
            throw new AssertionError("no bootstrapper");
        }

        @Override
        public PluginBootstrapContextImpl bootstrapContext(PluginProvider<? extends PluginBootstrap> provider) {
            throw new AssertionError("no bootstrapper");
        }

        @Override
        public void addToTree(PluginMeta meta) {
        }

        @Override
        public io.papermc.paper.plugin.provider.entrypoint.DependencyContext tree() {
            return null;
        }

        @Override
        public void groupsChanged() {
        }

        @Override
        public void list(Plugin plugin) {
            rig.plugins.add(plugin);
        }

        @Override
        public Permission permission(String name) {
            return permissions.get(name);
        }

        @Override
        public void addPermissions(List<Permission> added) {
            added.forEach(permission -> permissions.put(permission.getName(), permission));
        }

        @Override
        public Collection<Permission> permissions() {
            return permissions.values();
        }

        @Override
        public Collection<Plugin> enabledPlugins() {
            return rig.plugins.stream().filter(Plugin::isEnabled).toList();
        }

        @Override
        public Object recipeTable() {
            return table;
        }

        @Override
        public Collection<?> recipes() {
            return recipes;
        }

        @Override
        public void enable(Plugin plugin) {
            var member = members.get(plugin.getName());
            log.add("onEnable " + member.name);
            try {
                member.enabled = true;
                member.onEnable.run();
            } catch (RuntimeException e) {
                member.enabled = false;
                windows.markBaseline();
                return;
            }
            event(member);
        }

        @Override
        public Logger logger() {
            return Logger.getAnonymousLogger();
        }

        @Override
        public org.bukkit.event.Event serverLoadEvent() {
            return null;
        }

        @Override
        public RegisteredListener[] serverLoadListeners() {
            return new RegisteredListener[0];
        }

        @Override
        public void recomputeBlockFlag() {
        }
    }

    /** The steps that take registrations back, as the live ones decide it. */
    private final class Steps implements CleanSteps {
        @Override
        public Work begin(PluginId id, TargetRef target, Mode mode, LoadProgress failed) {
            log.add("undo " + target.name() + " " + mode);
            var registrations = new Registrations(mode, windows, failed, server);
            CleanStep list = step("plugin-list", run -> {
                if (!mode.keepsEntry()) rig.plugins.removeIf(listed -> listed == target.plugin());
            });
            CleanStep clean = step("permissions", run -> {
                var owned = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
                owned.addAll(target.meta().getPermissions());
                owned.addAll(registrations.permissions(target.name()));
                windows.permissionsOfOthers(target.name()).forEach(owned::remove);
                server.permissions.values().removeIf(owned::contains);
                var recipes = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
                recipes.addAll(registrations.recipes(target.name()));
                windows.recipesOfOthers(target.name()).forEach(recipes::remove);
                server.recipes.removeIf(recipes::contains);
            });
            var ledger = new LedgerStep(windows, registrations::mixed, "mixed", () -> {
            });
            return new Work() {
                @Override
                public List<CleanStep> before() {
                    return List.of();
                }

                @Override
                public List<CleanStep> after() {
                    return Stream.concat(residual.stream(), Stream.of(clean, list, ledger)).toList();
                }

                @Override
                public List<WeakReference<ClassLoader>> closed() {
                    return List.of(new WeakReference<>(EngineRig.LOADER));
                }

                @Override
                public List<CleanStep> finish() {
                    return List.of();
                }

                @Override
                public boolean prunePending() {
                    return false;
                }

                @Override
                public boolean prune() {
                    return false;
                }

                @Override
                public int sweep() {
                    return 0;
                }
            };
        }

        @Override
        public List<Reason> left(TargetRef target, Mode mode) {
            return List.of();
        }

        private static CleanStep step(String name, java.util.function.Consumer<CleanRun> body) {
            return new CleanStep() {
                @Override
                public String name() {
                    return name;
                }

                @Override
                public void run(CleanRun run) {
                    body.accept(run);
                }
            };
        }
    }

    @TempDir
    Path folder;
    private final List<CleanStep> residual = new ArrayList<>();
    private final List<String> log = new ArrayList<>();
    private final List<JarFile> jars = new ArrayList<>();
    private final Map<String, Member> members = new LinkedHashMap<>();
    private final EngineRig rig = new EngineRig();
    private final Server server = new Server();
    private final EnableWindowListener windows = new EnableWindowListener(new EnableWindowListener.Source() {
        @Override
        public Collection<Permission> permissions() {
            return server.permissions();
        }

        @Override
        public Collection<?> recipes() {
            return server.recipes();
        }
    });
    private final PluginEngine engine = engine();
    private final Member a = member("A");
    private final Member b = member("B");

    private PluginEngine engine() {
        for (var i = 0; i < 20; i++) server.recipes.add("old " + i);
        var builder = new ProviderBuilder(parent -> null, List::of, loader -> {
        });
        var finder = new LoaderFinder(loader -> null, List::of);
        java.util.function.Function<Reason, String> text = reason -> reason.key().path() + reason.args();
        var activator = new PluginActivator(server, (id, rec) -> session(id), builder, finder, new BootstrapFeatures(context -> List.of(), Optional.empty()),
            rig.mark, new PluginActivator.Windows() {
                @Override
                public void baseline(Collection<Permission> permissions, Collection<?> recipes) {
                    windows.markBaseline(permissions, recipes);
                }

                @Override
                public void begun(String plugin, Collection<Permission> permissions, Collection<?> recipes) {
                    windows.begun(plugin, permissions, recipes);
                }
            }, text, EngineProblem::english, StepTrace.OFF);
        var unloader = new Unloader(rig, new Steps(), rig.mark, text, EngineProblem::english, StepTrace.OFF);
        var finish = new OperationFinish(rig, rig, rig, text, EngineProblem::english, rig.problems::add, StepTrace.OFF);
        return new PluginEngine(rig, new JarPreparer(builder, new Prewarm(d -> null), EngineProblem::english), builder, activator, unloader, finish, rig.state,
            new PluginEngine.Parts(rig, finder, rig.times, Optional.empty(), (id, jar, classes, loaders) -> log.add("loaded " + id.name()),
                EngineProblem::english, text, rig.problems::add, StepTrace.OFF));
    }

    private LoadCommands.Session session(PluginId id) {
        return (LoadCommands.Session) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{LoadCommands.Session.class}, (proxy, method, args) -> {
            log.add("commands " + method.getName() + " " + id.name());
            return method.getName().equals("apply") ? List.of() : null;
        });
    }

    private Member member(String name) {
        var made = new Member(name);
        members.put(name, made);
        return made;
    }

    private void event(Member member) {
        rig.mark.enabled(member.plugin);
        WindowEvents.enabled(windows, member.name);
    }

    @AfterEach
    void close() throws IOException {
        for (var jar : jars) jar.close();
        assertTrue(rig.balanced());
    }

    private void begin(Member member) throws Exception {
        engine.begin(member.prepared(), LoadRig.options(false), rig);
    }

    private void complete(Member member) throws Exception {
        assertEquals(member.id(), engine.complete(member.id(), rig).id());
    }

    private EngineException fails(org.junit.jupiter.api.function.Executable call) {
        return assertThrows(EngineException.class, call);
    }

    private Permission add(String name) {
        var made = new Permission(name);
        server.permissions.put(name, made);
        return made;
    }

    private Object recipe(String name) {
        var made = new String(name);
        server.recipes.add(made);
        return made;
    }

    private Set<String> permissions() {
        return Set.copyOf(server.permissions.keySet());
    }

    private static List<String> names(Collection<Permission> permissions) {
        return permissions.stream().map(Permission::getName).sorted().toList();
    }

    // ---- order and dependencies

    @Test
    void bothAreLoadedBeforeTheFirstIsEnabled() throws Exception {
        b.required = Set.of(a.id());
        begin(a);
        begin(b);
        assertFalse(a.enabled || b.enabled);
        complete(a);
        complete(b);
        assertEquals(List.of("onLoad A", "commands pause A", "onLoad B", "commands pause B", "commands resume A", "onEnable A", "commands fire A",
            "commands apply A", "loaded A", "commands resume B", "onEnable B", "commands fire B", "commands apply B", "loaded B"), log);
        assertEquals(List.of(), engine.finishOperation(rig).residues());
    }

    @Test
    void aRequiredPluginMustBeEnabledOrBegun() throws Exception {
        b.required = Set.of(a.id(), new PluginId("Missing"));
        begin(a);
        var failed = fails(() -> begin(b));
        assertTrue(failed.getMessage().contains("[B, Missing]"), failed.getMessage());
        assertEquals(Left.REMOVED, failed.left());
        assertFalse(log.contains("undo B FAILED_LOAD"), "nothing was touched");
        complete(a);
    }

    @Test
    void aPluginThatIsListedButNeitherEnabledNorBegunIsNoDependency() throws Exception {
        rig.plugins.add(a.plugin);
        b.required = Set.of(a.id());
        assertTrue(fails(() -> begin(b)).getMessage().contains("[B, A]"));
    }

    @Test
    void aBegunPluginIsUndoneWhenTheOneItRequiresCouldNotBeEnabled() throws Exception {
        b.required = Set.of(a.id());
        a.onEnable = () -> {
            throw new IllegalStateException("boom");
        };
        begin(a);
        begin(b);
        assertEquals(Left.REMOVED, fails(() -> complete(a)).left());
        var failed = fails(() -> complete(b));
        assertTrue(failed.getMessage().startsWith("failure.missing-dependency[B, A]"), failed.getMessage());
        assertEquals(Left.REMOVED, failed.left());
        assertFalse(log.contains("onEnable B"));
        assertEquals(List.of(), rig.plugins);
        assertEquals(Set.of(), permissions());
    }

    @Test
    void theNameOfABegunPluginIsTaken() throws Exception {
        begin(a);
        assertTrue(fails(() -> begin(a)).getMessage().contains("name-taken"));
        complete(a);
    }

    // ---- what belongs to whom (D3)

    @Test
    void aFailureOfOneMemberTakesExactlyWhatIsItsOwn() throws Exception {
        a.onLoad = () -> {
            add("a.load");
            recipe("a load");
        };
        b.onLoad = () -> {
            add("b.load");
            recipe("b load");
        };
        a.onEnable = () -> {
            add("a.enable");
            recipe("a enable");
            throw new IllegalStateException("boom");
        };
        begin(a);
        begin(b);
        fails(() -> complete(a));
        assertEquals(Set.of("b.declared", "b.load"), permissions());
        assertEquals(21, server.recipes.size());
        assertTrue(server.recipes.contains("b load"));
    }

    @Test
    void withdrawingTakesExactlyWhatWasAddedInTheFirstPhaseWhateverHappenedSince() throws Exception {
        var other = member("Other");
        b.onLoad = () -> {
            add("b.load");
            recipe("b load");
        };
        a.onEnable = () -> {
            add("a.enable");
            recipe("a enable");
            other.enabled = true;
            rig.plugins.add(other.plugin);
            server.table = new Object();
            add("other.enable");
        };
        begin(a);
        begin(b);
        complete(a);
        var ticket = engine.withdraw(b.id(), false, rig);
        assertEquals(Set.of("a.declared", "a.enable", "other.enable"), permissions());
        assertFalse(server.recipes.contains("b load"));
        assertTrue(server.recipes.contains("a enable"));
        assertEquals(List.of(), ticket.residues(), "nothing of it is mixed with anything");
        assertEquals(1, ticket.loaders().size());
        assertEquals("1", ticket.version());
    }

    @Test
    void aMemberThatEnabledAnotherPluginAndFailedStillTakesItsFirstPhaseBack() throws Exception {
        var other = member("Other");
        a.onLoad = () -> {
            add("a.load");
            recipe("a load");
        };
        a.onEnable = () -> {
            other.enabled = true;
            rig.plugins.add(other.plugin);
            add("other.enable");
            throw new IllegalStateException("boom");
        };
        begin(a);
        var failed = fails(() -> complete(a));
        assertEquals(Set.of("other.enable"), permissions());
        assertFalse(server.recipes.contains("a load"));
        assertTrue(failed.residues().stream().anyMatch(line -> line.contains("mixed")), "what came with the other plugin may stay, and that is said");
    }

    @Test
    void whatWasMixedInTheFirstPhaseStaysAndIsReported() throws Exception {
        var other = member("Other");
        a.onLoad = () -> {
            other.enabled = true;
            rig.plugins.add(other.plugin);
            add("other.enable");
            recipe("other recipe");
        };
        begin(a);
        var ticket = engine.withdraw(a.id(), false, rig);
        assertEquals(Set.of("other.enable"), permissions());
        assertTrue(server.recipes.contains("other recipe"));
        assertTrue(ticket.residues().stream().anyMatch(line -> line.contains("mixed")));
    }

    @Test
    void theWindowOfAMemberHoldsBothPhasesAndNothingOfAnotherMember() throws Exception {
        a.onLoad = () -> add("a.load");
        b.onLoad = () -> {
            add("b.load");
            recipe("b load");
        };
        a.onEnable = () -> add("a.enable");
        b.onEnable = () -> add("b.enable");
        begin(a);
        begin(b);
        assertEquals(List.of("b.declared", "b.load"), names(windows.permissionsOfOthers("A")), "claimed while it is only begun");
        complete(a);
        complete(b);
        assertEquals(List.of("a.declared", "a.enable", "a.load"), names(windows.permissions("A")));
        assertEquals(List.of("b.declared", "b.enable", "b.load"), names(windows.permissions("B")));
        assertEquals(List.of("b load"), windows.recipes("B"));
        assertEquals(List.of(), windows.recipes("A"));
        // the next unload takes the first phase along
        b.enabled = false;
        engine.unload(b.id(), rig);
        assertEquals(Set.of("a.declared", "a.load", "a.enable"), permissions());
        assertFalse(server.recipes.contains("b load"));
    }

    @Test
    void whatAnybodyRegistersBetweenThePhasesIsNobodys() throws Exception {
        begin(a);
        add("between");
        complete(a);
        assertEquals(List.of("a.declared"), names(windows.permissions("A")));
    }

    @Test
    void theSinglePathKeepsItsMarksFromBeforeTheConstructor() throws Exception {
        a.onLoad = () -> add("a.load");
        engine.load(a.prepared(), LoadRig.options(false), rig);
        assertEquals(List.of("a.declared", "a.load"), names(windows.permissions("A")));
        assertEquals(List.of("onLoad A", "onEnable A", "commands fire A", "commands apply A", "loaded A"), log);
    }

    // ---- taking a begun plugin down

    @Test
    void withdrawIsTheUndoOfAFailedLoadAndUsesItUp() throws Exception {
        begin(a);
        engine.withdraw(a.id(), false, rig);
        assertTrue(log.contains("undo A FAILED_LOAD"));
        assertEquals(List.of(), rig.plugins);
        assertThrows(IllegalStateException.class, () -> engine.withdraw(a.id(), false, rig));
        assertThrows(IllegalStateException.class, () -> engine.complete(a.id(), rig));
        for (var jar : jars) assertThrows(IllegalStateException.class, jar::size, "the jar is closed");
        assertFalse(windows.hasWindow("A"));
        assertEquals(List.of(), engine.finishOperation(rig).residues());
        rig.tick();
        assertEquals(List.of(), rig.state.taken());
    }

    /** A begun plugin was never enabled, so the server's disable never runs for it: the real step takes back what its onLoad registered. */
    @Test
    void withdrawTakesListenersTasksServicesChannelsAndHandlersOfTheFirstPhaseBack() throws Exception {
        var in = Internals.resolve();
        var listeners = new HandlerList();
        var type = new MonitorableLifecycleEventType<LifecycleEventOwner, LifecycleEvent>("staged-test", LifecycleEventOwner.class);
        var messenger = new StandardMessenger();
        var global = new FoliaGlobalRegionScheduler();
        var calls = new ArrayList<String>();
        var handlers = new LifecycleHandlers(in.plugins());
        residual.add(new ResidualDisable(new ResidualDisable.Server(recording(BukkitScheduler.class, calls), global, recording(AsyncScheduler.class, calls),
            recording(ServicesManager.class, calls), messenger, List::of), in.misc(), handlers));
        try {
            for (var member : List.of(a, b)) {
                member.onLoad = () -> {
                    listeners.register(new RegisteredListener(new Listener() {
                    }, (l, e) -> {
                    }, EventPriority.NORMAL, member.plugin, false));
                    messenger.registerOutgoingPluginChannel(member.plugin, member.name.toLowerCase() + ":channel");
                    type.newHandler(event -> {
                    }).registerFrom(member.plugin);
                };
                begin(member);
            }
            var ticket = engine.withdraw(b.id(), false, rig);
            assertEquals(List.of(a.plugin), Stream.of(listeners.getRegisteredListeners()).map(RegisteredListener::getPlugin).toList());
            assertEquals(Set.of(), messenger.getOutgoingChannels(b.plugin));
            assertEquals(Set.of("a:channel"), messenger.getOutgoingChannels(a.plugin));
            assertEquals(0, handlers.ownedBy(owner -> owner == b.plugin).size());
            assertEquals(1, handlers.ownedBy(owner -> owner == a.plugin).size());
            assertTrue(calls.containsAll(List.of("BukkitScheduler.cancelTasks B", "AsyncScheduler.cancelTasks B", "ServicesManager.unregisterAll B")), calls.toString());
            assertFalse(calls.stream().anyMatch(call -> call.endsWith(" A")), calls.toString());
            assertTrue(ticket.cleaned().stream().anyMatch(count -> count.what().equals("listeners")));
            engine.withdraw(a.id(), false, rig);
            assertEquals(0, listeners.getRegisteredListeners().length);
        } finally {
            in.misc().handlerLists().remove(listeners);
            in.plugins().lifecycleEventTypes().remove(type);
        }
    }

    private static <T> T recording(Class<T> type, List<String> calls) {
        return type.cast(Proxy.newProxyInstance(StagedLoadTest.class.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (args != null && args[0] instanceof Plugin plugin) calls.add(type.getSimpleName() + "." + method.getName() + " " + plugin.getName());
            return List.class.isAssignableFrom(method.getReturnType()) || Collection.class == method.getReturnType() ? List.of() : null;
        }));
    }

    @Test
    void aPluginThatWasDisabledBeforeStaysListed() throws Exception {
        begin(a);
        engine.withdraw(a.id(), true, rig);
        assertTrue(log.contains("undo A FAILED_LOAD_LISTED"));
        assertEquals(List.of(a.plugin), rig.plugins);
        assertEquals(Set.of(), permissions());
        engine.unload(a.id(), rig);
        assertEquals(List.of(), rig.plugins);
    }

    @Test
    void withdrawIsAskedForQuietLikeAnyOther() throws Exception {
        begin(a);
        engine.withdraw(a.id(), false, rig);
        rig.quietAnswers.add(false);
        assertFalse(engine.quiet(a.id()));
        assertTrue(engine.quiet(a.id()));
    }

    @Test
    void anUnloadOfABegunPluginIsAWithdraw() throws Exception {
        begin(a);
        engine.unload(a.id(), rig);
        assertTrue(log.contains("undo A FAILED_LOAD"));
        assertEquals(List.of(), engine.finishOperation(rig).residues());
    }

    @Test
    void whatIsStillBegunAtTheEndIsTakenDownAndReported() throws Exception {
        begin(a);
        begin(b);
        var report = engine.finishOperation(rig);
        assertEquals(List.of("residue.begun[B]", "residue.begun[A]"), report.residues());
        assertEquals(List.of("undo B FAILED_LOAD", "undo A FAILED_LOAD"), log.stream().filter(line -> line.startsWith("undo")).toList());
        assertEquals(List.of(), rig.plugins);
        assertEquals(List.of(), engine.finishOperation(rig).residues());
    }

    @Test
    void whatIsCalledOutsideOfAMainTaskIsRefused() throws Exception {
        var jar = a.prepared();
        rig.main = false;
        assertThrows(IllegalStateException.class, () -> engine.begin(jar, LoadRig.options(false), rig));
        assertThrows(IllegalStateException.class, () -> engine.complete(a.id(), rig));
        assertThrows(IllegalStateException.class, () -> engine.withdraw(a.id(), false, rig));
        rig.main = true;
        assertTrue(engine.staged());
    }

    // ---- with the rig of one plugin

    @Test
    void aFailureAnywhereInEitherPhaseIsUndone() throws Exception {
        for (var line : List.of("baseline", "register", "addToTree", "constructor", "list", "onLoad", "commands pause", "commands resume", "enable", "onEnable",
            "commands plugin true true", "commands apply", "blockFlag")) {
            var one = new EngineRig();
            one.load.failAt = line;
            var jar = one.prepared(Files.createDirectories(folder.resolve(line.replace(' ', '-'))));
            var engine = one.engine();
            var failed = fails(() -> {
                engine.begin(jar, LoadRig.options(false), new PluginEngineTest.Both(one));
                engine.complete(EngineRig.ID, new PluginEngineTest.Both(one));
            });
            assertTrue(failed.getMessage().contains("boom"), line + ": " + failed.getMessage());
            assertEquals(Left.REMOVED, failed.left(), line);
            assertEquals(List.of(CleanSteps.Mode.FAILED_LOAD), one.modes, line);
            assertEquals(List.of(), engine.finishOperation(one).residues(), line);
            one.closeJars();
        }
    }

    @Test
    void aWithdrawThatCannotTakeTheEntryOutSaysSoAndOneThatFailsStillClosesTheJar() throws Exception {
        for (var how : List.of("stays", "fails", "gone")) {
            var one = new EngineRig();
            var jar = one.prepared(Files.createDirectories(folder.resolve(how)));
            var engine = one.engine();
            engine.begin(jar, LoadRig.options(false), new PluginEngineTest.Both(one));
            if (!how.equals("gone")) one.plugins.add(one.load.instance);
            one.entryStays = how.equals("stays");
            if (how.equals("fails")) one.failAt = "begin FAILED_LOAD";
            var failed = fails(() -> engine.withdraw(EngineRig.ID, how.equals("gone"), one));
            assertEquals(how.equals("gone") ? Left.REMOVED : Left.DISABLED_LISTED, failed.left(), how);
            for (var open : one.jars()) assertThrows(IllegalStateException.class, open::size, how);
            assertThrows(IllegalStateException.class, () -> engine.withdraw(EngineRig.ID, false, one));
        }
    }

    @Test
    void aForcedRegistryEntryIsAResidueOfTheTicket() throws Exception {
        var one = new EngineRig(true);
        one.load.gate = Optional.of((context, id, options) -> List.of(new FeatureFinding(id, Feature.REGISTRY, Support.FORCE_ONLY, "entries stay")));
        one.load.bootstrapTypes.add(io.papermc.paper.registry.event.RegistryEvents.ENCHANTMENT.compose());
        var jar = one.prepared(folder);
        var engine = one.engine();
        engine.begin(jar, LoadRig.options(false), new PluginEngineTest.Both(one));
        var ticket = engine.withdraw(EngineRig.ID, false, one);
        assertTrue(ticket.residues().contains("entries stay"));
        assertEquals(List.of("permissions", "plugin-list", "loaders"), ticket.cleaned().stream().map(count -> count.what()).toList());
        assertEquals(List.of(), one.counted, "no count appears twice");
    }
}
