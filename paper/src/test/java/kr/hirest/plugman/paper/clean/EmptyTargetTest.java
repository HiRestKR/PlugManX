package kr.hirest.plugman.paper.clean;

import com.google.common.graph.GraphBuilder;
import io.papermc.paper.plugin.entrypoint.dependency.SimpleMetaDependencyTree;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.types.MonitorableLifecycleEventType;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.clean.RecipeSelector.Candidate;
import kr.hirest.plugman.paper.engine.EmptyTarget;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.NamedTranslator;
import kr.hirest.plugman.paper.testkit.ZombieLoader;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.SimplePluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The warm-up runs the real cleaners on the target that nothing belongs to: every one leaves everything where it is. */
class EmptyTargetTest {
    private static final Internals INTERNALS = Internals.resolve();

    private static <T> T proxy(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(EmptyTargetTest.class.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> {
            throw new AssertionError("called: " + m);
        }));
    }

    /** Runs the step and says that it did nothing: no count, no residue, no failure, and the same state as before. */
    private static void harmless(CleanStep step, Supplier<?> state) {
        var before = state.get();
        var report = new Cleaner(List.of(step), reason -> reason.key().path()).run(EmptyTarget.make());
        assertEquals(List.of(), report.failures(), step.name());
        assertEquals(List.of(), report.counts(), step.name());
        assertEquals(List.of(), report.residues(), step.name());
        assertEquals(before, state.get(), step.name());
    }

    @Test
    void noPluginCanHaveItsNameOrBeItsInstance() {
        var name = EmptyTarget.make().name();
        assertFalse(name.matches("[A-Za-z0-9 _.-]+"), "what plugin.yml accepts");
        assertFalse(Key.parseableNamespace(EmptyTarget.make().meta().namespace()), "no key can be in its namespace");
        var target = EmptyTarget.make();
        assertFalse(target.owns(null));
        assertFalse(target.owns(FakePlugins.plugin(name)));
        assertFalse(target.owns(FakePlugins.plugin(EmptyTarget.make().meta())), "an earlier one");
        assertFalse(target.classOwned(this));
        assertFalse(target.classOwned(""));
        assertTrue(target.loaders().isEmpty());
        assertEquals(null, target.plugin());
    }

    @Test
    void theListsOfTheServerStay() {
        var tree = new SimpleMetaDependencyTree(GraphBuilder.directed().build());
        var plugins = new ArrayList<Plugin>();
        for (var name : List.of("A", "B")) {
            var meta = FakePlugins.meta(name, List.of(name + "2"), List.of(), List.of("nobody", EmptyTarget.make().name()));
            tree.add(meta);
            plugins.add(FakePlugins.plugin(meta));
        }
        var names = new HashMap<String, Plugin>(Map.of("a", plugins.get(0), "b", plugins.get(1)));
        harmless(new DependencyTreeCleaner(() -> tree, INTERNALS.plugins()::dependencies, () -> plugins),
            () -> List.of(tree.getGraph().nodes().toString(), tree.getGraph().edges().toString(), INTERNALS.plugins().dependencies(tree).toString()));
        harmless(new PluginListCleaner(new Object(), plugins, names), () -> List.of(List.copyOf(plugins), Map.copyOf(names)));
        var storage = new ArrayList<Object>(List.of(Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginProvider.class},
            (p, m, a) -> m.getName().equals("getMeta") ? plugins.getFirst().getPluginMeta() : m.getName().equals("equals") ? p == a[0] : 1)));
        harmless(new ProviderCleaner(() -> List.of(storage)), () -> List.copyOf(storage));
    }

    @Test
    @SuppressWarnings("removal")
    void thePermissionsAndRecipesStay() {
        var manager = new SimplePluginManager(null, null);
        var permission = new Permission("other.use", PermissionDefault.TRUE);
        manager.permissions.put("other.use", permission);
        manager.defaultPerms.get(true).add(permission);
        manager.defaultPerms.get(false).add(permission);
        var subject = new PermissibleBase(null) {
            @Override
            public synchronized void recalculatePermissions() {
            }
        };
        subject.addAttachment(FakePlugins.plugin("Other"));
        harmless(new PermissionCleaner(new PermissionStore.Direct(manager), INTERNALS.entities(), () -> List.of(subject), name -> List.of()),
            () -> List.of(Map.copyOf(manager.permissions), List.copyOf(manager.defaultPerms.get(true)), List.copyOf(manager.defaultPerms.get(false)),
                List.copyOf(INTERNALS.entities().attachments(subject))));
        var all = List.of(new Candidate("other:sword", "other", true, new Object()), new Candidate("minecraft:stick", "minecraft", true, new Object()));
        harmless(new RecipeCleaner(new RecipeAccess() {
            @Override
            public List<Candidate> candidates() {
                return all;
            }

            @Override
            public int remove(List<Candidate> chosen) {
                throw new AssertionError("removes " + chosen);
            }
        }, name -> List.of(), name -> List.of()), () -> all);
    }

    @Test
    void theTasksAndHandlersStay() {
        var other = FakePlugins.plugin("Other");
        var global = new FoliaGlobalRegionScheduler();
        global.runDelayed(other, task -> {
        }, 5);
        var capture = new DeadlineCapture(INTERNALS.schedulers(), global);
        var task = global.run(FakePlugins.plugin("PlugManX"), held -> {
        });
        capture.capture(task);
        harmless(new TaskCleaner(INTERNALS.schedulers(), global, capture, List::of),
            () -> INTERNALS.schedulers().globalTasks(global).values().stream().mapToInt(List::size).sum());
        assertFalse(task.isCancelled());

        var type = new MonitorableLifecycleEventType<LifecycleEventOwner, LifecycleEvent>("empty-target-test", LifecycleEventOwner.class);
        try {
            type.newHandler(event -> {
            }).registerFrom(other);
            var handlers = new LifecycleHandlers(INTERNALS.plugins());
            var server = new ResidualDisable.Server(proxy(org.bukkit.scheduler.BukkitScheduler.class), proxy(io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler.class),
                proxy(io.papermc.paper.threadedregions.scheduler.AsyncScheduler.class), proxy(org.bukkit.plugin.ServicesManager.class),
                proxy(org.bukkit.plugin.messaging.Messenger.class), () -> {
                throw new AssertionError("worlds");
            });
            harmless(new ResidualDisable(server, INTERNALS.misc(), handlers), () -> handlers.ownedBy(owner -> owner == other).size());
            harmless(new HandlerListCleaner(INTERNALS.misc(), INTERNALS.classLoaders(), () -> List.of("tp.Event")).remove(), () -> List.copyOf(INTERNALS.misc().handlerLists()));
        } finally {
            INTERNALS.plugins().lifecycleEventTypes().remove(type);
        }
    }

    @Test
    void theStaticTablesStay() {
        var translator = new NamedTranslator(Key.key("other", "texts"));
        GlobalTranslator.translator().addSource(translator);
        try {
            for (var step : StaticRegistryCleaner.steps(INTERNALS.misc())) {
                harmless(step, () -> {
                    var sources = new ArrayList<>();
                    GlobalTranslator.translator().sources().forEach(sources::add);
                    return List.of(sources, Map.copyOf(INTERNALS.misc().serializationAliases()), List.of(java.util.logging.Logger.getLogger("").getHandlers()));
                });
            }
        } finally {
            GlobalTranslator.translator().removeSource(translator);
        }
        harmless(new GentleUnloads(), () -> 0);
        harmless(new MapCleaner(List::of), () -> 0);
        harmless(new MetadataCleaner(() -> {
            throw new AssertionError("no plugin, no question");
        }), () -> 0);
        harmless(new CallbackCleaner(INTERNALS.misc(), () -> List.of(new HashMap<>(Map.of("id", this)))), () -> 0);
        harmless(HiddenEntityReset.live(INTERNALS.entities()).capture(), () -> 0);
        var sameName = new ZombieLoader(FakePlugins.meta(EmptyTarget.make().name()), false);
        harmless(new LoaderCloser(library -> null, () -> List.of(sameName), gone -> {
            throw new AssertionError("unregistered");
        }), () -> sameName.closed);
        harmless(GoalCleaner.live(INTERNALS.entities(), INTERNALS.classLoaders(), () -> List.of("tp.Goal")), () -> 0);
    }
}
