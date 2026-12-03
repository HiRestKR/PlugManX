package kr.hirest.plugman.paper.clean;

import com.google.common.graph.GraphBuilder;
import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaEntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import io.papermc.paper.plugin.entrypoint.dependency.SimpleMetaDependencyTree;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.DelegatingEvent;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.OwnedEvent;
import kr.hirest.plugman.paper.testkit.OwnedGoal;
import kr.hirest.plugman.paper.testkit.OwnedHolder;
import kr.hirest.plugman.paper.testkit.OwnedPermission;
import kr.hirest.plugman.paper.testkit.StoringEvent;
import kr.hirest.plugman.paper.testkit.ZombieLoader;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import org.bukkit.World;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.SimplePluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Findings of the L2 review, written against the code as reviewed; each fails there. */
@SuppressWarnings("removal")
class ReviewRound1Test {
    private static final Internals INTERNALS = Internals.resolve();

    // ---- 1: a list the target only hands out is not its own ----

    @Test
    void aListThatAnEventOfTheTargetOnlyDelegatesToOrStoresFromAServerEventStays() throws Exception {
        var own = new IsolatedLoader(DelegatingEvent.class, StoringEvent.class);
        var classes = List.of(own.loadClass(DelegatingEvent.class.getName()), own.loadClass(StoringEvent.class.getName()));
        var foreign = OwnedEvent.getHandlerList();
        var table = new ArrayList<HandlerList>(List.of(foreign));
        var cleaner = new HandlerListCleaner(() -> table, loader -> true,
            (loader, name) -> classes.stream().filter(type -> type.getName().equals(name)).findFirst().orElse(null),
            () -> List.of(DelegatingEvent.class.getName(), StoringEvent.class.getName()));
        var ref = new TargetRef(FakePlugins.meta("Target"), null, List.of(own));

        var report = new Cleaner(List.of(cleaner.collect(), cleaner.remove()), reason -> "").run(ref);

        assertEquals(List.of(), report.failures());
        assertEquals(List.of(foreign), table, "the list of the server event was not the target's to remove");
        assertEquals(List.of(), report.counts());
    }

    // ---- 3: recipes ----

    @Test
    void aLedgerHolderThatWasNotAddedAtRunTimeIsNeverRemoved() {
        var vanilla = new RecipeSelector.Candidate("key", "minecraft", false, new Object());
        assertEquals(List.of(), RecipeSelector.select(List.of(vanilla), "target", List.of(vanilla.holder())));
    }

    // ---- 4: provided names own no edges ----

    @Test
    void aProvidedNameKeepsTheEdgesOfARealPluginOfThatName() {
        var tree = new SimpleMetaDependencyTree(GraphBuilder.directed().build());
        var lib = FakePlugins.meta("Lib", List.of(), List.of(), List.of());
        var vault = FakePlugins.meta("Vault", List.of(), List.of("Lib"), List.of());
        var vaultX = FakePlugins.meta("VaultX", List.of("Vault"), List.of(), List.of());
        tree.add(lib);
        tree.add(vault);
        tree.add(vaultX);
        var loaded = List.of(FakePlugins.plugin(lib), FakePlugins.plugin(vault), FakePlugins.plugin(vaultX));
        var target = loaded.get(2);
        var step = new DependencyTreeCleaner(() -> tree, INTERNALS.plugins()::dependencies, () -> loaded);

        new Cleaner(List.of(step), reason -> "").run(new TargetRef(vaultX, target, List.of()));

        assertTrue(tree.getGraph().hasEdgeConnecting("Vault", "Lib"), "the real Vault keeps its dependency edge");
        assertFalse(tree.getGraph().hasEdgeConnecting("VaultX", "Vault"));
        assertTrue(INTERNALS.plugins().dependencies(tree).contains("Vault"), "the real Vault still supplies its name");
    }

    // ---- 7: plugin code in one item does not stop the rest, and what was done is counted ----

    private static final class QuietPermissible extends PermissibleBase {
        QuietPermissible() {
            super(null);
        }

        @Override
        public synchronized void recalculatePermissions() {
        }
    }

    @Test
    void aRemovalCallbackThatThrowsDoesNotLeaveTheOtherAttachments() {
        var target = FakePlugins.plugin("Target");
        var first = new QuietPermissible();
        var second = new QuietPermissible();
        first.addAttachment(target).setRemovalCallback(attachment -> {
            throw new NoClassDefFoundError("closed loader");
        });
        first.addAttachment(target);
        second.addAttachment(target);
        var store = new PermissionStore.Direct(new SimplePluginManager(null, null));
        var step = new PermissionCleaner(store, INTERNALS.entities(), () -> List.of(first, second), name -> List.of());

        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(target.getPluginMeta(), target, List.of()));

        assertEquals(List.of(), INTERNALS.entities().attachments(first));
        assertEquals(List.of(), INTERNALS.entities().attachments(second));
        assertEquals(1, report.failures().size());
        assertEquals(List.of(new CleanCount("attachments", 3)), report.counts(), "counted although the step failed");
    }

    private HumanEntity human(String name, List<String> closed, boolean failing, InventoryHolder holder) {
        var inventory = (Inventory) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Inventory.class}, (p, m, a) -> holder);
        var view = (InventoryView) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{InventoryView.class}, (p, m, a) -> inventory);
        return (HumanEntity) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{HumanEntity.class}, (p, m, a) -> switch (m.getName()) {
            case "getOpenInventory" -> view;
            case "getUniqueId" -> UUID.randomUUID();
            case "closeInventory" -> {
                closed.add(name);
                if (failing) throw new NoClassDefFoundError("closed loader");
                yield null;
            }
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void aCloseHandlerThatThrowsDoesNotLeaveTheOtherPlayersGuis() {
        var own = new IsolatedLoader(OwnedHolder.class);
        var target = FakePlugins.plugin("Target");
        var closed = new ArrayList<String>();
        var humans = List.of(
            human("first", closed, true, (InventoryHolder) own.instance(OwnedHolder.class)),
            human("second", closed, false, (InventoryHolder) own.instance(OwnedHolder.class)));
        var step = new UiCleaner(new GuiOwnerLedger(), INTERNALS.entities(), () -> humans, List::of);

        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(target.getPluginMeta(), target, List.of(own)));

        assertEquals(List.of("first", "second"), closed);
        assertEquals(1, report.failures().size());
        assertEquals(List.of(new CleanCount("inventories", 1)), report.counts());
    }

    @Test
    void aLoaderThatCannotBeUnregisteredDoesNotLeaveTheNextOneOpen() {
        var meta = FakePlugins.meta("Target");
        var first = new ZombieLoader(meta, false);
        var second = new ZombieLoader(meta, false);
        var step = new LoaderCloser(INTERNALS.classLoaders(), List::of, loader -> {
            if (loader == first) throw new NoClassDefFoundError("gone");
        });
        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(meta, null, List.of(first, second)));
        assertTrue(first.closed && second.closed);
        assertEquals(1, report.failures().size());
    }

    private static EntityScheduler scheduler() throws ReflectiveOperationException {
        var factory = sun.reflect.ReflectionFactory.getReflectionFactory();
        var made = (EntityScheduler) factory.newConstructorForSerialization(EntityScheduler.class, Object.class.getDeclaredConstructor()).newInstance();
        set(made, "stateLock", new Object());
        set(made, "oneTimeDelayed", new Long2ObjectOpenHashMap<>());
        set(made, "currentlyExecuting", new ArrayDeque<>());
        return made;
    }

    private static void set(Object owner, String field, Object value) throws ReflectiveOperationException {
        var f = owner.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(owner, value);
    }

    private static Object entry(Consumer<?> run) throws ReflectiveOperationException {
        var type = Class.forName(EntityScheduler.class.getName() + "$ScheduledTask");
        Constructor<?> make = type.getDeclaredConstructor(Consumer.class, Consumer.class);
        make.setAccessible(true);
        return make.newInstance(run, null);
    }

    private static Consumer<?> wrapped(Plugin plugin) throws ReflectiveOperationException {
        var wrap = FoliaEntityScheduler.class.getDeclaredMethod("wrap", Plugin.class, Runnable.class);
        wrap.setAccessible(true);
        return (Consumer<?>) wrap.invoke(null, plugin, (Runnable) () -> {
        });
    }

    @Test
    void anErrorInTheGlobalPartDoesNotSkipTheEntityPart() throws Exception {
        var meta = FakePlugins.meta("Target");
        var mine = FakePlugins.plugin(meta);
        var global = new FoliaGlobalRegionScheduler();
        var broken = (Plugin) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Plugin.class}, (p, m, a) -> switch (m.getName()) {
            case "isEnabled" -> true;
            case "getPluginMeta" -> throw new NoClassDefFoundError("closed loader");
            default -> throw new UnsupportedOperationException(m.getName());
        });
        global.runDelayed(broken, task -> {
        }, 3);
        var scheduler = scheduler();
        INTERNALS.schedulers().entityTasks(scheduler).computeIfAbsent(4L, (long key) -> new ArrayList<>()).add(entry(wrapped(mine)));
        INTERNALS.schedulers().entityTasks(scheduler).computeIfAbsent(5L, (long key) -> new ArrayList<>()).add(entry(wrapped(FakePlugins.plugin("Other"))));
        var step = new TaskCleaner(INTERNALS.schedulers(), global, new DeadlineCapture(INTERNALS.schedulers(), global), () -> List.of(scheduler));

        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(meta, null, List.of()));

        assertEquals(1, report.failures().size());
        assertEquals(List.of(new CleanCount("entity-tasks", 1)), report.counts(), "the wrapper lambda of the server is found by its captured plugin");
    }

    @Test
    void aGoalThatCannotBeRemovedThroughTheSelectorIsRemovedDirectly() {
        var own = new IsolatedLoader(OwnedGoal.class);
        var selector = new GoalSelector() {
            @Override
            public void removeGoal(Goal goal) {
                throw new NoClassDefFoundError("closed loader");
            }
        };
        var second = new GoalSelector();
        selector.addGoal(1, (Goal) own.instance(OwnedGoal.class));
        second.addGoal(1, (Goal) own.instance(OwnedGoal.class));
        var step = new GoalCleaner(() -> List.of(selector, second));

        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(FakePlugins.meta("Target"), null, List.of(own)));

        assertEquals(0, second.getAvailableGoals().size(), "the next selector was visited");
        assertEquals(0, selector.getAvailableGoals().size(), "removed directly after the selector failed");
        assertEquals(List.of(new CleanCount("mob-goals", 2)), report.counts());
    }

    // ---- 8: no throwable in a report ----

    @Test
    void aStepFailureHoldsTextOnly() {
        for (var field : StepFailure.class.getDeclaredFields()) {
            assertFalse(Throwable.class.isAssignableFrom(field.getType()), field.getName());
        }
    }

    // ---- 10: services of other plugins ----

    @Test
    void aForeignServiceRegistrationWithAProviderOfTheTargetIsRemovedOthersAreReported() {
        var own = new IsolatedLoader(OwnedHolder.class, kr.hirest.plugman.paper.testkit.Marker.class);
        var target = FakePlugins.plugin("Target");
        var foreignPlugin = FakePlugins.plugin("Other");
        var calls = new ArrayList<String>();
        var viaProvider = new RegisteredServiceProvider<Object>(Object.class, own.instance(kr.hirest.plugman.paper.testkit.Marker.class), ServicePriority.Normal, foreignPlugin);
        var innocent = new RegisteredServiceProvider<Object>(Object.class, new Object(), ServicePriority.Normal, foreignPlugin);
        var services = (ServicesManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ServicesManager.class}, (p, m, a) -> switch (m.getName()) {
            case "getRegistrations" -> a[0] instanceof Class<?> ? List.of(viaProvider, innocent) : List.of();
            case "getKnownServices" -> List.of(Object.class);
            case "unregister" -> {
                calls.add("unregister " + (a.length == 2 && a[1] == viaProvider.getProvider()));
                yield null;
            }
            case "unregisterAll" -> {
                calls.add("unregisterAll");
                yield null;
            }
            default -> throw new UnsupportedOperationException(m.getName());
        });
        var server = serverWith(services, new ArrayList<>());
        var step = new ResidualDisable(server, INTERNALS.misc(), new kr.hirest.plugman.paper.lifecycle.LifecycleHandlers(INTERNALS.plugins()));

        var report = new Cleaner(List.of(step), reason -> reason.key().path()).run(new TargetRef(target.getPluginMeta(), target, List.of(own)));

        assertTrue(calls.contains("unregister true"), calls.toString());
        assertTrue(report.counts().stream().anyMatch(count -> count.what().equals("services") && count.count() == 1), report.counts().toString());
    }

    private ResidualDisable.Server serverWith(ServicesManager services, List<World> worlds) {
        var bukkit = (org.bukkit.scheduler.BukkitScheduler) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{org.bukkit.scheduler.BukkitScheduler.class}, (p, m, a) -> m.getName().equals("getPendingTasks") ? List.of() : null);
        var async = (io.papermc.paper.threadedregions.scheduler.AsyncScheduler) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{io.papermc.paper.threadedregions.scheduler.AsyncScheduler.class}, (p, m, a) -> null);
        return new ResidualDisable.Server(bukkit, new FoliaGlobalRegionScheduler(), async, services, new org.bukkit.plugin.messaging.StandardMessenger(), () -> worlds);
    }

    // ---- 11: tickets are removed, never listed ----

    @Test
    void chunkTicketsAreRemovedWithoutBeingListed() {
        var target = FakePlugins.plugin("Target");
        var removed = new ArrayList<String>();
        var world = (World) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{World.class}, (p, m, a) -> {
            if (m.getName().equals("removePluginChunkTickets")) removed.add("removed");
            else throw new AssertionError("listing tickets can load chunks on the main thread: " + m.getName());
            return null;
        });
        var services = (ServicesManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ServicesManager.class}, (p, m, a) -> m.getName().equals("getRegistrations") || m.getName().equals("getKnownServices") ? List.of() : null);
        var step = new ResidualDisable(serverWith(services, List.of(world)), INTERNALS.misc(), new kr.hirest.plugman.paper.lifecycle.LifecycleHandlers(INTERNALS.plugins()));
        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(target.getPluginMeta(), target, List.of()));
        assertEquals(List.of(), report.failures());
        assertEquals(List.of("removed"), removed);
    }

    // ---- 14: a cancelled open leaves no trace ----

    @Test
    void theOpenHandlerIgnoresCancelledEvents() throws NoSuchMethodException {
        var handler = GuiOwnerLedger.class.getMethod("opened", InventoryOpenEvent.class).getAnnotation(EventHandler.class);
        assertTrue(handler.ignoreCancelled());
    }

    @Test
    void anOwnedPermissionClassStillWorksInTheUnchangedPath() {
        assertEquals("owned.subclass", new OwnedPermission().getName());
    }
}
