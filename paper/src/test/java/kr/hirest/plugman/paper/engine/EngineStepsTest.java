package kr.hirest.plugman.paper.engine;

import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.clean.BlockReloadFlag;
import kr.hirest.plugman.paper.clean.CallbackCleaner;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.clean.Cleaner;
import kr.hirest.plugman.paper.clean.DeadlineCapture;
import kr.hirest.plugman.paper.clean.DependencyTreeCleaner;
import kr.hirest.plugman.paper.clean.GentleUnloads;
import kr.hirest.plugman.paper.clean.GoalCleaner;
import kr.hirest.plugman.paper.clean.GuiOwnerLedger;
import kr.hirest.plugman.paper.clean.HandlerListCleaner;
import kr.hirest.plugman.paper.clean.HiddenEntityReset;
import kr.hirest.plugman.paper.clean.LoaderCloser;
import kr.hirest.plugman.paper.clean.MapCleaner;
import kr.hirest.plugman.paper.clean.MetadataCleaner;
import kr.hirest.plugman.paper.clean.PermissionCleaner;
import kr.hirest.plugman.paper.clean.ProviderCleaner;
import kr.hirest.plugman.paper.clean.QuietCheck;
import kr.hirest.plugman.paper.clean.RecipeCleaner;
import kr.hirest.plugman.paper.clean.StaticRegistryCleaner;
import kr.hirest.plugman.paper.clean.TaskCleaner;
import kr.hirest.plugman.paper.clean.UiCleaner;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The engine's own cleaning steps, what a failed load may take back, and the ids of the engine's problems. */
class EngineStepsTest {
    private final TargetRef target = new TargetRef(FakePlugins.meta("Target"), null, List.of());
    private final EnableWindowListener windows = new EnableWindowListener(new EnableWindowListener.Source() {
        @Override
        public Collection<Permission> permissions() {
            return List.of();
        }

        @Override
        public Collection<?> recipes() {
            return List.of();
        }
    });

    @Test
    void theCommandStepPassesCountsAndResiduesOnAndIsFatal() {
        var step = new CommandStep(() -> new OperationCommands.Gone(List.of(new CleanCount("commands", 3), new CleanCount("help", 2)),
            List.of(Reason.of(MessageKey.RESIDUE_COMMAND_REDIRECT, "a", "B")), true));
        assertFalse(step.prunePending(), "unknown before it ran");
        var report = new Cleaner(List.of(step), r -> r.key().path() + r.args()).run(target);
        assertEquals(List.of(new CleanCount("commands", 3), new CleanCount("help", 2)), report.counts());
        assertEquals(List.of("residue.command-redirect[a, B]"), report.residues());
        assertTrue(step.prunePending());
        var broken = new Cleaner(List.of(new CommandStep(() -> {
            throw new IllegalStateException("boom");
        })), r -> "").run(target);
        assertTrue(broken.fatal(), "a load of the same name must not follow");
    }

    @Test
    void theLedgerStepReportsMixedRegistrationsAndForgets() {
        var dropped = new AtomicBoolean();
        var mixed = new Cleaner(List.of(new LedgerStep(windows, () -> true, "mixed", () -> dropped.set(true))), r -> r.key().path()).run(target);
        assertEquals(List.of("residue.remaining"), mixed.residues());
        assertTrue(dropped.get());
        assertEquals(List.of(), new Cleaner(List.of(new LedgerStep(windows, () -> false, "mixed", () -> {
        })), r -> r.key().path()).run(target).residues());
    }

    @Test
    void aLoadThatEnabledAnotherPluginTakesNothingBackByTime() throws Exception {
        var rig = new LoadRig(false);
        Plugin old = FakePlugins.plugin("Old");
        rig.enabledOthers.add(old);
        var progress = rig.progress();
        rig.activator().activate(progress, LoadRig.options(false), rig);
        assertFalse(progress.othersEnabled(List.of(old, rig.instance)));
        assertTrue(progress.othersEnabled(List.of(FakePlugins.plugin("Old"))), "by identity: another instance of the name is another plugin");
    }

    @Test
    void theStateBeginsOnceAndNotWhenBeginningFails() {
        var begun = new ArrayList<String>();
        var state = new OperationState(() -> begun.add("begin"), snapshot -> true);
        assertFalse(state.resendNeeded());
        state.begin();
        state.begin();
        assertEquals(1, begun.size());
        assertTrue(state.resendNeeded());
        state.cleaned(List.of(new CleanCount("recipes", 1)));
        assertFalse(state.permissionsChanged());
        state.cleaned(List.of(new CleanCount("default-permissions", 1)));
        assertTrue(state.permissionsChanged());
        state.close();
        assertFalse(state.permissionsChanged());
        var failing = new OperationState(() -> {
            throw new IllegalStateException("boom");
        }, snapshot -> true);
        try {
            failing.begin();
        } catch (IllegalStateException expected) {
            assertFalse(failing.active());
        }
    }

    @Test
    void aQuietSnapshotHoldsNothingOfThePlugin() {
        for (var field : QuietCheck.Snapshot.class.getDeclaredFields()) {
            assertFalse(Plugin.class.isAssignableFrom(field.getType()) || ClassLoader.class.isAssignableFrom(field.getType()), field.toString());
        }
    }

    @Test
    void everyProblemHasItsOwnIdAndItsArgumentsFit() {
        var ids = new HashSet<String>();
        for (var problem : EngineProblem.values()) {
            assertTrue(ids.add(problem.id()), problem.id());
            assertTrue(problem.id().matches("[a-z-]+"), problem.id());
            var slots = problem.english(List.of("a", "b", "c", "d"));
            assertFalse(slots.contains("%"), slots);
        }
        assertEquals("damaged entry x: wrong checksum", new EngineProblem.Found(EngineProblem.WRONG_CHECKSUM, "x").text(EngineProblem::english));
        assertEquals("wrong-checksum[x]", new EngineProblem.Found(EngineProblem.WRONG_CHECKSUM, "x").text((p, args) -> p.id() + args));
    }

    /** The real cleaners that can be made without a server; the two others need one and are checked on it. */
    @Test
    void theNamesInTheOrderAreThoseOfTheRealCleaners() {
        var in = Internals.resolve();
        var scheduler = new FoliaGlobalRegionScheduler();
        var handlers = new LifecycleHandlers(in.plugins());
        var lists = new HandlerListCleaner(in.misc(), in.classLoaders(), List::of);
        var manager = (PluginManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginManager.class}, (p, m, a) -> null);
        var permissions = new PermissionCleaner(null, manager, in.entities(), List::of, name -> List.of(), name -> List.of());
        var real = new ArrayList<CleanStep>(List.of(HiddenEntityReset.live(in.entities()).capture(),
            new TaskCleaner(in.schedulers(), scheduler, new DeadlineCapture(in.schedulers(), scheduler), List::of),
            new CommandStep(() -> OperationCommands.Gone.NOTHING),
            permissions,
            new RecipeCleaner(kr.hirest.plugman.paper.clean.RecipeRefresh.live(), name -> List.of(), name -> List.of()), new MetadataCleaner(List::of), new CallbackCleaner(in.misc(), List::of),
            new MapCleaner(List::of), GoalCleaner.live(in.entities(), in.classLoaders(), List::of), lists.remove(), new GentleUnloads(),
            ProviderCleaner.live(), new DependencyTreeCleaner(in.plugins()), new BlockReloadFlag(handlers), new LedgerStep(windows, () -> false, "mixed", () -> {
            }), LoaderCloser.live(in.classLoaders())));
        real.addAll(StaticRegistryCleaner.steps(in.misc()));
        var names = new HashSet<String>();
        for (var step : real) assertTrue(names.add(step.name()), step.name());
        var expected = new HashSet<>(CleanOrder.AFTER);
        expected.removeAll(List.of("residual-disable", "plugin-list"));
        assertEquals(expected, names);
        assertEquals(CleanOrder.BEFORE, List.of(UiCleaner.live(new GuiOwnerLedger(), in.entities()).name(), lists.collect().name(), permissions.collect().name()));
    }
}
