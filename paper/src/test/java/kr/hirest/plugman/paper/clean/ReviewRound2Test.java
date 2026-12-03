package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.OwnedGoal;
import kr.hirest.plugman.paper.testkit.StackProbe;
import kr.hirest.plugman.paper.testkit.ZombieLoader;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.SimplePluginManager;
import org.bukkit.scheduler.BukkitWorker;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rulings of the L2 review, as tests of the fixed code. */
@SuppressWarnings({"removal", "unchecked"})
class ReviewRound2Test {
    private static final Internals INTERNALS = Internals.resolve();

    // ---- permissions claimed by another plugin's window ----

    @Test
    void aPermissionObjectThatAnotherPluginsWindowClaimsIsKeptEvenWhenTheDescriptionListsItsName() {
        var manager = new SimplePluginManager(null, null);
        var claimed = new Permission("target.shared", PermissionDefault.TRUE);
        var mine = new Permission("target.mine", PermissionDefault.TRUE);
        for (var permission : List.of(claimed, mine)) {
            manager.permissions.put(permission.getName(), permission);
            manager.defaultPerms.get(true).add(permission);
            manager.defaultPerms.get(false).add(permission);
        }
        var meta = FakePlugins.meta("Target", claimed, mine);
        var step = new PermissionCleaner(new PermissionStore.Direct(manager), INTERNALS.entities(), List::of, name -> List.of(),
            name -> name.equals("target") ? List.of(claimed) : List.of());

        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(meta, null, List.of()));

        assertEquals(List.of(new CleanCount("permissions", 1), new CleanCount("default-permissions", 2)), report.counts());
        assertEquals(Set.of("target.shared"), manager.permissions.keySet());
        assertTrue(manager.defaultPerms.get(true).stream().anyMatch(held -> held == claimed));
    }

    // ---- loaders: a library loader is counted as a library loader ----

    @Test
    void aLibraryLoaderThatComesFirstIsStillCountedAsALibraryLoader() {
        var meta = FakePlugins.meta("Target");
        var library = new ZombieLoader(meta, false);
        var main = new ZombieLoader(meta, false);
        var step = new LoaderCloser(loader -> loader == main ? library : null, List::of, loader -> {
        });
        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(meta, null, List.of(library, main)));
        assertEquals(Set.of(new CleanCount("loaders", 1), new CleanCount("library-loaders", 1)), Set.copyOf(report.counts()));
        assertTrue(library.closed && main.closed);
    }

    // ---- entity tasks of the server's wrapper whose plugin cannot be read ----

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

    @Test
    void aWrapperWithoutAReadablePluginIsLeftAndReportedAsACountNotATick() throws Exception {
        var meta = FakePlugins.meta("Target");
        var mine = FakePlugins.plugin(meta);
        var global = new FoliaGlobalRegionScheduler();
        Plugin captured = mine;
        Consumer<Object> readable = entity -> captured.getName();
        Consumer<Object> unreadable = entity -> {
        };
        var scheduler = scheduler();
        INTERNALS.schedulers().entityTasks(scheduler).computeIfAbsent(4L, (long key) -> new ArrayList<>()).add(entry(readable));
        INTERNALS.schedulers().entityTasks(scheduler).computeIfAbsent(5L, (long key) -> new ArrayList<>()).add(entry(unreadable));
        var step = new TaskCleaner(INTERNALS.schedulers(), global, new DeadlineCapture(INTERNALS.schedulers(), global),
            () -> List.of(scheduler), Class::isHidden);

        var report = new Cleaner(List.of(step), reason -> reason.key().path() + " " + reason.args()).run(new TargetRef(meta, mine, List.of()));

        assertEquals(List.of(new CleanCount("entity-tasks", 1)), report.counts());
        assertEquals(List.of("residue.remaining [엔티티 스케줄러 작업, 1, 소유자를 읽을 수 없음]"), report.residues());
        assertEquals(1, INTERNALS.schedulers().entityTasks(scheduler).size());
    }

    // ---- the GUI ledger walks a real stack ----

    @Test
    void theLedgerFindsThePluginLoaderOnTheStackAndNothingOutsideOne() throws Exception {
        var zombie = new ZombieLoader(FakePlugins.meta("Opener"), false, StackProbe.class);
        var probe = zombie.instance(StackProbe.class);
        var ledger = new GuiOwnerLedger();
        Supplier<Object> action = ledger::loadersOnStack;
        var found = (Collection<ClassLoader>) probe.getClass().getMethod("call", Supplier.class).invoke(probe, action);
        assertEquals(1, found.size());
        assertTrue(found.contains(zombie));
        assertTrue(ledger.loadersOnStack().isEmpty(), "no plugin frame on this stack");
    }

    // ---- quiet once the loaders are gone ----

    @Test
    void collectedLoadersMeanQuietEvenWhileAnOldTaskIsStillListed() throws Exception {
        var plugin = FakePlugins.plugin("Target");
        var task = (ScheduledTask) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ScheduledTask.class}, (p, m, a) -> switch (m.getName()) {
            case "getOwningPlugin" -> plugin;
            case "getExecutionState" -> ScheduledTask.ExecutionState.RUNNING;
            default -> throw new UnsupportedOperationException(m.getName());
        });
        var check = new QuietCheck(() -> List.of(task), List::<BukkitWorker>of, List::of);
        var snapshot = check.snapshot(new TargetRef(plugin.getPluginMeta(), plugin, List.of(new IsolatedLoader())));
        var field = QuietCheck.Snapshot.class.getDeclaredField("loaders");
        field.setAccessible(true);
        for (var ref : (List<WeakReference<ClassLoader>>) field.get(snapshot)) {
            assertNotNull(ref);
            ref.clear();
        }
        assertTrue(check.quiet(snapshot), "what is collected cannot be running");
    }

    // ---- seams over the live suppliers ----

    @Test
    void theLiveSuppliersTakeTheirObjectsFromSeamsThatIgnoreForeignOnes() {
        assertEquals(List.of(), MapCleaner.viewsOf(List.of("x", Optional.empty(), Optional.of("y"), new Object())));
        assertEquals(List.of(), CallbackCleaner.packMapsOf(List.of("x", new Object())));
    }

    @Test
    void aTargetWithoutALoadedGoalClassIsSkippedBeforeAnySelectorIsListed() {
        var own = new IsolatedLoader(OwnedGoal.class);
        var meta = FakePlugins.meta("Target");
        var loaded = new LoadedClasses() {
            @Override
            public boolean canAsk(ClassLoader loader) {
                return loader == own;
            }

            @Override
            public Class<?> find(ClassLoader loader, String name) {
                try {
                    return name.equals(OwnedGoal.class.getName()) ? own.loadClass(name) : null;
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        var withGoal = GoalCleaner.loadedGoalClass(() -> List.of(OwnedGoal.class.getName(), "x.Other"), loaded);
        var without = GoalCleaner.loadedGoalClass(() -> List.of("x.Other"), loaded);
        var ref = new TargetRef(meta, null, List.of(own));
        assertTrue(withGoal.test(ref));
        assertFalse(without.test(ref));

        var listed = new boolean[1];
        var step = new GoalCleaner(() -> {
            listed[0] = true;
            return List.of();
        }, without);
        new Cleaner(List.of(step), reason -> "").run(ref);
        assertFalse(listed[0]);
    }

    private static final class CountingPermissible extends org.bukkit.permissions.PermissibleBase {
        int recalculations;
        boolean failsToRemove;

        CountingPermissible() {
            super(null);
        }

        @Override
        public synchronized void recalculatePermissions() {
            recalculations++;
        }

        @Override
        public void removeAttachment(org.bukkit.permissions.PermissionAttachment attachment) {
            if (failsToRemove) throw new NoClassDefFoundError("closed loader");
            super.removeAttachment(attachment);
        }
    }

    private PermissionCleaner attachmentsOnly(CountingPermissible subject) {
        return new PermissionCleaner(new PermissionStore.Direct(new SimplePluginManager(null, null)), INTERNALS.entities(), () -> List.of(subject), name -> List.of());
    }

    @Test
    void aThrowingRemovalCallbackStillGetsThePermissionsRecalculated() {
        var target = FakePlugins.plugin("Target");
        var subject = new CountingPermissible();
        subject.addAttachment(target).setRemovalCallback(attachment -> {
            throw new NoClassDefFoundError("closed loader");
        });
        var before = subject.recalculations;
        var report = new Cleaner(List.of(attachmentsOnly(subject)), reason -> "").run(new TargetRef(target.getPluginMeta(), target, List.of()));
        assertEquals(1, report.failures().size());
        assertTrue(subject.recalculations > before, "the server skips its recalculation when the callback throws");
    }

    @Test
    void anAttachmentThatTheServerCouldNotRemoveIsRemovedFromTheListDirectly() {
        var target = FakePlugins.plugin("Target");
        var subject = new CountingPermissible();
        subject.addAttachment(target);
        subject.failsToRemove = true;
        var report = new Cleaner(List.of(attachmentsOnly(subject)), reason -> "").run(new TargetRef(target.getPluginMeta(), target, List.of()));
        assertEquals(List.of(), INTERNALS.entities().attachments(subject));
        assertEquals(List.of(new CleanCount("attachments", 1)), report.counts());
        assertEquals(1, report.failures().size());
    }

    // ---- text-only failures ----

    @Test
    void aFailureKeepsTheFirstFortyFramesAndTheCauseChainAsText() {
        var deep = recurse(80);
        var failure = StepFailure.of("step", new IllegalStateException("outer", deep), true);
        assertTrue(failure.trace().contains("Caused by: java.lang.IllegalArgumentException: bottom"));
        assertTrue(failure.trace().lines().filter(line -> line.startsWith("\tat ")).count() <= 40);
        assertEquals("step: java.lang.IllegalStateException: outer", failure.message());
        assertTrue(failure.fatal());
    }

    private static Throwable recurse(int depth) {
        if (depth == 0) return new IllegalArgumentException("bottom");
        return recurse(depth - 1);
    }
}
