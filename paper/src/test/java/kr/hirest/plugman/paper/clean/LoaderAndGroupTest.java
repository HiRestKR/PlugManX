package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.entrypoint.classloader.group.LockingClassLoaderGroup;
import io.papermc.paper.plugin.entrypoint.classloader.group.StaticPluginClassLoaderGroup;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.ZombieLoader;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderAndGroupTest {
    private static final Internals INTERNALS = Internals.resolve();

    @Test
    void ownLoadersAndZombiesOfTheSameMetaAreUnregisteredAndClosedOthersStay() {
        var meta = FakePlugins.meta("Target");
        var main = new ZombieLoader(meta, false);
        var zombie = new ZombieLoader(meta, false);
        var foreign = new ZombieLoader(FakePlugins.meta("Target"), false);
        var unregistered = new ArrayList<ConfiguredPluginClassLoader>();
        var step = new LoaderCloser(INTERNALS.classLoaders(), () -> List.of(main, zombie, foreign), unregistered::add);

        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(meta, null, List.of(main)));

        assertEquals(List.of(new CleanCount("loaders", 2)), report.counts());
        assertTrue(main.closed && zombie.closed);
        assertFalse(foreign.closed, "a loader of another meta object, even of the same name");
        assertEquals(List.of(main, zombie), unregistered);
        assertEquals(2, step.closed().size());
        assertTrue(step.closed().stream().allMatch(ref -> ref.get() == main || ref.get() == zombie));
    }

    @Test
    void aLoaderThatCannotBeClosedIsReportedAndTheRestGoesOn() {
        var meta = FakePlugins.meta("Target");
        var stuck = new ZombieLoader(meta, true);
        var fine = new ZombieLoader(meta, false);
        var unregistered = new ArrayList<ConfiguredPluginClassLoader>();
        var step = new LoaderCloser(INTERNALS.classLoaders(), List::of, unregistered::add);
        var report = new Cleaner(List.of(step), reason -> reason.key().path() + " " + reason.args()).run(new TargetRef(meta, null, List.of(stuck, fine)));
        assertTrue(fine.closed);
        assertEquals(2, unregistered.size());
        assertEquals(1, report.residues().size());
        assertTrue(report.residues().getFirst().startsWith("residue.close [Target, java.io.IOException: file is locked"), report.residues().getFirst());
        assertEquals(List.of(), report.failures());
    }

    @Test
    void staticGroupListsBecomeCopyOnWriteOnceAndKeepTheirLoaders() {
        var meta = FakePlugins.meta("Target");
        var loader = new ZombieLoader(meta, false);
        var inner = new StaticPluginClassLoaderGroup(new ArrayList<>(List.of(loader)), candidate -> true, null);
        var locked = new LockingClassLoaderGroup(inner);
        assertFalse(INTERNALS.classLoaders().groupLoaders(inner) instanceof CopyOnWriteArrayList<?>);
        var groups = new ClassLoaderGroups(INTERNALS.classLoaders(), () -> List.of(locked, "something else"));

        assertEquals(1, groups.makeConcurrent());
        assertTrue(INTERNALS.classLoaders().groupLoaders(inner) instanceof CopyOnWriteArrayList<?>);
        assertEquals(List.of(loader), INTERNALS.classLoaders().groupLoaders(inner));
        assertEquals(0, groups.makeConcurrent(), "safe to repeat");
    }
}
