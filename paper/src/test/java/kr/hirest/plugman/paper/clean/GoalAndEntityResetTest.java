package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.OwnedGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GoalAndEntityResetTest {
    @Test
    void goalsDefinedByTheTargetLeaveTheSelectorOthersStay() {
        var own = new IsolatedLoader(OwnedGoal.class);
        var selector = new GoalSelector();
        var mine = (Goal) own.instance(OwnedGoal.class);
        var foreign = new OwnedGoal();
        selector.addGoal(1, mine);
        selector.addGoal(2, foreign);
        var step = new GoalCleaner(() -> List.of(selector));

        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(FakePlugins.meta("Target"), null, List.of(own)));

        assertEquals(List.of(new CleanCount("mob-goals", 1)), report.counts());
        assertEquals(1, selector.getAvailableGoals().size());
        assertTrue(selector.getAvailableGoals().stream().anyMatch(wrapped -> wrapped.getGoal() == foreign));
        assertEquals(List.of(), new Cleaner(List.of(step), reason -> "").run(new TargetRef(FakePlugins.meta("Target"), null, List.of(own))).counts());
    }

    // ---- hidden entities, with a viewer that behaves like CraftPlayer: one reference per plugin NAME ----

    private static Entity entity(UUID id, boolean visibleByDefault) {
        return (Entity) Proxy.newProxyInstance(GoalAndEntityResetTest.class.getClassLoader(), new Class<?>[]{Entity.class}, (p, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> id;
            case "isVisibleByDefault" -> visibleByDefault;
            case "hashCode" -> id.hashCode();
            case "equals" -> p == a[0];
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    /** CraftPlayer.getPluginWeakReference, addInvertedVisibility, removeInvertedVisibility and the two packets. */
    private static final class ServerLikeViewer implements HiddenEntityReset.Viewer {
        final Map<Plugin, WeakReference<Plugin>> references = new WeakHashMap<>();
        final Map<UUID, Set<WeakReference<Plugin>>> hidden = new HashMap<>();
        final Map<UUID, Entity> world = new HashMap<>();
        final List<String> packets = new ArrayList<>();

        WeakReference<Plugin> reference(Plugin plugin) {
            return references.computeIfAbsent(plugin, WeakReference::new);
        }

        private boolean addInverted(Plugin plugin, Entity entity) {
            var set = hidden.get(entity.getUniqueId());
            if (set != null) {
                set.add(reference(plugin));
                return false;
            }
            set = new HashSet<>();
            set.add(reference(plugin));
            hidden.put(entity.getUniqueId(), set);
            return true;
        }

        private boolean removeInverted(Plugin plugin, Entity entity) {
            var set = hidden.get(entity.getUniqueId());
            if (set == null) return false;
            set.remove(reference(plugin));
            if (!set.isEmpty()) return false;
            hidden.remove(entity.getUniqueId());
            return true;
        }

        @Override
        public Map<UUID, Set<WeakReference<Plugin>>> hidden() {
            return hidden;
        }

        @Override
        public Entity find(UUID id) {
            return world.get(id);
        }

        @Override
        public void show(Plugin plugin, Entity entity) {
            if (entity.isVisibleByDefault() ? removeInverted(plugin, entity) : addInverted(plugin, entity)) packets.add("show " + entity.getUniqueId());
        }

        @Override
        public void hide(Plugin plugin, Entity entity) {
            if (entity.isVisibleByDefault() ? addInverted(plugin, entity) : removeInverted(plugin, entity)) packets.add("hide " + entity.getUniqueId());
        }
    }

    private final ServerLikeViewer viewer = new ServerLikeViewer();
    private final Plugin old = FakePlugins.plugin("Target");
    private final Plugin fresh = FakePlugins.plugin("Target");
    private final HiddenEntityReset reset = new HiddenEntityReset(() -> List.of(viewer), () -> viewer.references);

    private CleanReport capture() {
        return new Cleaner(List.of(reset.capture()), reason -> reason.key().path() + " " + reason.args()).run(new TargetRef(old.getPluginMeta(), old, List.of()));
    }

    private CleanReport finish() {
        return new Cleaner(List.of(reset.reset()), reason -> "").run(new TargetRef(old.getPluginMeta(), old, List.of()));
    }

    private Entity visible() {
        var id = UUID.randomUUID();
        var entity = entity(id, true);
        viewer.world.put(id, entity);
        return entity;
    }

    @Test
    void theNewInstanceThatHidesTheSameEntityAgainKeepsItHiddenWithoutAPacket() {
        var entity = visible();
        viewer.hide(old, entity);
        assertEquals(List.of("hide " + entity.getUniqueId()), viewer.packets);
        capture();
        viewer.hide(fresh, entity);
        assertFalse(viewer.reference(fresh).get() == old, "the new instance got a reference of its own");

        var report = finish();

        assertEquals(List.of(new CleanCount("hidden-entities", 1)), report.counts());
        assertEquals(List.of("hide " + entity.getUniqueId()), viewer.packets, "no show packet: the entity stays hidden");
        assertEquals(1, viewer.hidden.get(entity.getUniqueId()).size());
        assertTrue(viewer.hidden.get(entity.getUniqueId()).contains(viewer.reference(fresh)));
    }

    @Test
    void whenTheOldReferenceWasTheLastTheEntityIsShownByTheServersOwnCode() {
        var entity = visible();
        viewer.hide(old, entity);
        viewer.packets.clear();
        capture();
        var report = finish();
        assertEquals(List.of(new CleanCount("hidden-entities", 1)), report.counts());
        assertEquals(List.of("show " + entity.getUniqueId()), viewer.packets);
        assertTrue(viewer.hidden.isEmpty());
        assertTrue(viewer.references.isEmpty(), "the old name is not left bound to the recorded reference");
    }

    @Test
    void anEntityThatTheOldInstanceShowedWhileInvisibleByDefaultIsHiddenAgain() {
        var id = UUID.randomUUID();
        var entity = entity(id, false);
        viewer.world.put(id, entity);
        viewer.show(old, entity);
        viewer.packets.clear();
        capture();
        finish();
        assertEquals(List.of("hide " + id), viewer.packets);
        assertTrue(viewer.hidden.isEmpty());
    }

    @Test
    void anotherPluginsReferenceKeepsTheEntityHiddenAndAnUnloadedEntityJustLosesTheReference() {
        var other = FakePlugins.plugin("Other");
        var shared = visible();
        viewer.hide(old, shared);
        viewer.hide(other, shared);
        var gone = visible();
        viewer.hide(old, gone);
        viewer.world.remove(gone.getUniqueId());
        viewer.packets.clear();
        capture();

        var report = finish();

        assertEquals(List.of(new CleanCount("hidden-entities", 2)), report.counts());
        assertEquals(List.of(), viewer.packets);
        assertEquals(1, viewer.hidden.get(shared.getUniqueId()).size());
        assertFalse(viewer.hidden.containsKey(gone.getUniqueId()));
        assertEquals(0, reset.reset(old), "idempotent");
    }

    @Test
    void withoutTheServersReferenceTableTheHiddenEntitiesAreKeptAndReported() {
        var entity = visible();
        viewer.hide(old, entity);
        var blind = new HiddenEntityReset(() -> List.of(viewer), () -> null);
        var report = new Cleaner(List.of(blind.capture(), blind.reset()), reason -> reason.key().path() + " " + reason.args())
            .run(new TargetRef(old.getPluginMeta(), old, List.of()));
        assertEquals(List.of(), report.counts());
        assertEquals(1, viewer.hidden.get(entity.getUniqueId()).size(), "nothing was touched");
        assertEquals(List.of("residue.remaining [숨긴 엔티티, 1, 플레이어 가시성]"), report.residues());
    }
}
