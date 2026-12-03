package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.OwnedPermission;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.SimplePluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("removal")
class PermissionCleanerTest {
    private static final Internals INTERNALS = Internals.resolve();

    /** A permissible whose recalculation needs no server. */
    private static final class QuietPermissible extends PermissibleBase {
        QuietPermissible() {
            super(null);
        }

        @Override
        public synchronized void recalculatePermissions() {
        }
    }

    /** What the server's permission manager is when nobody replaced it. */
    private static final class StupidSPMPermissionManagerWrapper {
    }

    private SimplePluginManager manager;
    private Plugin target;
    private Plugin lookalike;
    private Plugin other;

    @BeforeEach
    void setUp() {
        manager = new SimplePluginManager(null, null);
        target = FakePlugins.plugin("Target");
        lookalike = FakePlugins.plugin("Target");
        other = FakePlugins.plugin("Other");
    }

    private Permission register(String name, PermissionDefault value) {
        var permission = new Permission(name, value);
        manager.permissions.put(name.toLowerCase(), permission);
        if (value == PermissionDefault.TRUE || value == PermissionDefault.OP) manager.defaultPerms.get(true).add(permission);
        if (value == PermissionDefault.TRUE || value == PermissionDefault.NOT_OP) manager.defaultPerms.get(false).add(permission);
        return permission;
    }

    private boolean inDefaults(Permission permission) {
        return manager.defaultPerms.get(true).stream().anyMatch(held -> held == permission)
            || manager.defaultPerms.get(false).stream().anyMatch(held -> held == permission);
    }

    private PermissionCleaner cleaner(List<PermissibleBase> subjects, Map<String, List<Permission>> ledger) {
        return new PermissionCleaner(new PermissionStore.Direct(manager), INTERNALS.entities(), () -> subjects,
            name -> ledger.getOrDefault(name, List.of()));
    }

    private TargetRef ref(Permission[] declared, ClassLoader... loaders) {
        return new TargetRef(FakePlugins.meta("Target", declared), target, List.of(loaders));
    }

    @Test
    void permissionsOfTheTargetAreRemovedFromTheTableAndFromBothDefaultSets() {
        var declared = register("target.use", PermissionDefault.TRUE);
        var opOnly = register("target.admin", PermissionDefault.OP);
        var fromCode = register("target.code", PermissionDefault.NOT_OP);
        var unrelated = register("other.use", PermissionDefault.TRUE);

        var report = new Cleaner(List.of(cleaner(List.of(), Map.of("target", List.of(fromCode)))), reason -> "")
            .run(ref(new Permission[]{declared, opOnly}));

        assertEquals(List.of(new CleanCount("permissions", 3), new CleanCount("default-permissions", 4)), report.counts());
        assertEquals(List.of(), report.failures());
        assertEquals(Set.of("other.use"), manager.permissions.keySet());
        assertFalse(inDefaults(declared) || inDefaults(opOnly) || inDefaults(fromCode));
        assertTrue(inDefaults(unrelated));
        assertEquals(0, new Cleaner(List.of(cleaner(List.of(), Map.of("target", List.of(fromCode)))), reason -> "")
            .run(ref(new Permission[]{declared, opOnly})).counts().size(), "idempotent");
    }

    @Test
    void anObjectOfAnotherPluginUnderTheSameNameStaysButTheOldOneLeavesTheDefaults() {
        var old = register("target.use", PermissionDefault.TRUE);
        manager.permissions.remove("target.use");
        var foreign = register("target.use", PermissionDefault.OP);
        var report = new Cleaner(List.of(cleaner(List.of(), Map.of())), reason -> "").run(ref(new Permission[]{old}));
        assertSame(foreign, manager.permissions.get("target.use"));
        assertTrue(inDefaults(foreign));
        assertFalse(inDefaults(old), "A18: the defaults are cleaned by identity also when the name maps to another object");
        assertEquals(List.of(new CleanCount("default-permissions", 2)), report.counts());
    }

    @Test
    void aPermissionClassOfTheTargetIsFoundWithoutADescriptionOrLedger() throws ReflectiveOperationException {
        var own = new IsolatedLoader(OwnedPermission.class);
        var permission = (Permission) own.instance(OwnedPermission.class);
        manager.permissions.put("owned.subclass", permission);
        var keep = register("kept", PermissionDefault.FALSE);
        var report = new Cleaner(List.of(cleaner(List.of(), Map.of())), reason -> "").run(ref(new Permission[0], own));
        assertEquals(List.of(new CleanCount("permissions", 1)), report.counts());
        assertEquals(Set.of("kept"), manager.permissions.keySet());
        assertSame(keep, manager.permissions.get("kept"));
    }

    @Test
    void attachmentsOfTheTargetAreRemovedFromEverySubjectOthersStay() {
        var first = new QuietPermissible();
        var second = new QuietPermissible();
        first.addAttachment(target, "a.b", true);
        var foreign = first.addAttachment(other);
        var sameName = first.addAttachment(lookalike);
        second.addAttachment(target);
        second.addAttachment(target);
        var report = new Cleaner(List.of(cleaner(List.of(first, second), Map.of())), reason -> "").run(ref(new Permission[0]));
        assertEquals(List.of(new CleanCount("attachments", 3)), report.counts());
        assertEquals(List.of(foreign, sameName), INTERNALS.entities().attachments(first));
        assertEquals(List.of(), INTERNALS.entities().attachments(second));
        assertFalse(first.isPermissionSet("a.b"));
    }

    /** A permissible that ignores the removal of an attachment. */
    private static final class StickyPermissible extends PermissibleBase {
        StickyPermissible() {
            super(null);
        }

        @Override
        public synchronized void recalculatePermissions() {
        }

        @Override
        public void removeAttachment(org.bukkit.permissions.PermissionAttachment attachment) {
        }
    }

    @Test
    void anAttachmentThatStaysAfterItsRemovalIsReportedNotCounted() {
        var sticky = new StickyPermissible();
        sticky.addAttachment(target);
        var report = new Cleaner(List.of(cleaner(List.of(sticky), Map.of())), reason -> reason.key().path() + " " + reason.args())
            .run(ref(new Permission[0]));
        assertEquals(List.of(), report.counts());
        assertEquals(List.of("residue.remaining [부여한 권한, 1, StickyPermissible]"), report.residues());
    }

    @Test
    void aFailureInThePermissionPartStillRunsTheAttachmentPart() {
        var subject = new QuietPermissible();
        subject.addAttachment(target);
        var broken = new PermissionStore.Direct(manager) {
            @Override
            public List<Permission> all() {
                throw new IllegalStateException("table unreadable");
            }
        };
        var step = new PermissionCleaner(broken, INTERNALS.entities(), () -> List.of(subject), name -> List.of());
        var report = new Cleaner(List.of(step), reason -> "").run(ref(new Permission[0]));
        assertEquals(1, report.failures().size());
        assertEquals(List.of(new CleanCount("attachments", 1)), report.counts());
    }

    @Test
    void theFormDependsOnWhoOwnsThePermissionManager() {
        assertInstanceOf(PermissionStore.Direct.class, PermissionStore.select(new StupidSPMPermissionManagerWrapper(), manager));
        assertInstanceOf(PermissionStore.Api.class, PermissionStore.select(new Object(), manager), "replaced by a plugin");
        assertInstanceOf(PermissionStore.Api.class, PermissionStore.select(null, manager));
        var plain = (PluginManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginManager.class}, (p, m, a) -> null);
        assertInstanceOf(PermissionStore.Api.class, PermissionStore.select(new StupidSPMPermissionManagerWrapper(), plain));
    }

    /** A permission manager that records what the API form asks of it. */
    private static final class Recording implements InvocationHandler {
        final Map<String, Permission> registered = new HashMap<>();
        final List<String> calls = new ArrayList<>();

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
            calls.add(method.getName());
            return switch (method.getName()) {
                case "getPermission" -> registered.get((String) args[0]);
                case "getPermissions" -> Set.copyOf(registered.values());
                case "removePermission" -> {
                    registered.remove((String) args[0]);
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    /** Its default can be changed without a server. */
    private static final class QuietPermission extends Permission {
        QuietPermission(String name) {
            super(name, PermissionDefault.TRUE);
        }

        @Override
        public void recalculatePermissibles() {
        }
    }

    @Test
    void theApiFormSetsTheDefaultToFalseThenRemovesAndReportsAReplacedObject() {
        var recording = new Recording();
        var api = (PluginManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginManager.class}, recording);
        var mine = new QuietPermission("target.use");
        var replaced = new QuietPermission("target.old");
        var foreign = new QuietPermission("target.old");
        recording.registered.put("target.use", mine);
        recording.registered.put("target.old", foreign);
        var step = new PermissionCleaner(new PermissionStore.Api(api), INTERNALS.entities(), () -> List.of(), name -> List.of());
        var report = new Cleaner(List.of(step), reason -> reason.key().path() + " " + reason.args()).run(ref(new Permission[]{mine, replaced}));
        assertEquals(PermissionDefault.FALSE, mine.getDefault());
        assertEquals(PermissionDefault.TRUE, replaced.getDefault(), "an object that is not registered is not touched");
        assertEquals(Map.of("target.old", foreign), recording.registered);
        assertEquals(List.of(new CleanCount("permissions", 1)), report.counts());
        assertEquals(List.of("residue.permission [target.old]"), report.residues());
    }

    private static Permissible subscriber(int hash, AtomicInteger calls) {
        return (Permissible) Proxy.newProxyInstance(PermissionCleanerTest.class.getClassLoader(), new Class<?>[]{Permissible.class}, (proxy, method, args) -> switch (method.getName()) {
            case "recalculatePermissions" -> {
                calls.incrementAndGet();
                yield null;
            }
            case "hashCode" -> hash;
            case "equals" -> proxy == args[0];
            case "toString" -> "subscriber" + hash;
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    @Test
    void recalculationReachesEverySubscriberOnce() {
        var calls = new AtomicInteger();
        var both = subscriber(1, calls);
        var onlyOp = subscriber(2, calls);
        var subscribers = (PluginManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginManager.class}, (p, m, a) -> {
            if (!m.getName().equals("getDefaultPermSubscriptions")) throw new UnsupportedOperationException();
            return (Boolean) a[0] ? Set.of(both, onlyOp) : Set.of(both);
        });
        assertEquals(2, PermissionCleaner.recalculateDefaults(subscribers));
        assertEquals(2, calls.get());
    }

    // ---- what the plugin itself took out of the table

    private org.bukkit.permissions.Permission replace(String name, PermissionDefault value) {
        manager.permissions.remove(name);
        return register(name, value);
    }

    /** Removing a permission does not take it out of the default sets. */
    private void removePermission(String name) {
        manager.permissions.remove(name);
    }

    @Test
    void anObjectThatThePluginReplacedOrRemovedItselfLeavesTheDefaults() {
        var first = register("target.*", PermissionDefault.OP);
        var second = replace("target.*", PermissionDefault.OP);
        var own = register("target.own", PermissionDefault.TRUE);
        var foreign = register("other.use", PermissionDefault.TRUE);
        var step = cleaner(List.of(), Map.of("target", List.of(second)));
        new Cleaner(List.of(step.collect()), reason -> "").run(ref(new Permission[0]));
        removePermission("target.*");
        removePermission("target.own");
        removePermission("other.use");
        var report = new Cleaner(List.of(step), reason -> "").run(ref(new Permission[0]));
        assertFalse(inDefaults(first), "replaced before anybody could see it");
        assertFalse(inDefaults(second));
        assertFalse(inDefaults(own), "no window, but it was there before the disable and has the name of the plugin");
        assertTrue(inDefaults(foreign), "nothing says that it was the target's");
        assertEquals(List.of(new CleanCount("default-permissions", 4)), report.counts(), "counted, so the defaults are calculated anew");
    }

    @Test
    void theObjectThatHasTheNameNowAndThoseOfOthersStayInTheDefaults() {
        var mine = register("target.use", PermissionDefault.TRUE);
        var now = replace("target.use", PermissionDefault.TRUE);
        var claimedOld = new Permission("target.use", PermissionDefault.TRUE);
        manager.defaultPerms.get(true).add(claimedOld);
        var step = new PermissionCleaner(new PermissionStore.Direct(manager), INTERNALS.entities(), List::of, name -> List.of(mine), name -> List.of(now, claimedOld));
        new Cleaner(List.of(step.collect(), step), reason -> "").run(ref(new Permission[0]));
        assertFalse(inDefaults(mine));
        assertTrue(inDefaults(now));
        assertTrue(inDefaults(claimedOld), "another window claims it");
        assertSame(now, manager.permissions.get("target.use"));
    }

    @Test
    void aPermissionThatIsStillRegisteredAfterTheDisableStays() {
        var late = register("target.late", PermissionDefault.TRUE);
        var step = cleaner(List.of(), Map.of());
        new Cleaner(List.of(step.collect(), step), reason -> "").run(ref(new Permission[0]));
        assertTrue(inDefaults(late));
        assertSame(late, manager.permissions.get("target.late"));
    }

    // ---- what the enable of the next instance leaves double, through the server's own permission manager

    /** The manager of a running server: its methods are what plugin code reaches through {@code PluginManager}. */
    private io.papermc.paper.plugin.PermissionManager server() {
        try {
            var wrapper = Class.forName("io.papermc.paper.plugin.manager.StupidSPMPermissionManagerWrapper").getDeclaredConstructor(SimplePluginManager.class);
            wrapper.setAccessible(true);
            return (io.papermc.paper.plugin.PermissionManager) wrapper.newInstance(manager);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private long inDefaults(String name) {
        return manager.defaultPerms.get(true).stream().filter(held -> held.getName().equals(name)).count();
    }

    private PermissionCleaner settling(Map<String, List<Permission>> ledger, Map<String, List<Permission>> claimed, AtomicInteger recalculated) {
        return new PermissionCleaner(new PermissionStore.Direct(manager), INTERNALS.entities(), List::of,
            name -> ledger.getOrDefault(name, List.of()), name -> claimed.getOrDefault(name, List.of()), recalculated::incrementAndGet);
    }

    @Test
    void aPluginEnabledBeforeTheWindowsThatRegistersItsNameAgainLeavesNoOldObjectInTheDefaults() {
        var server = server();
        var old = new Permission("early.use", PermissionDefault.OP);
        server.addPermission(old);
        var ledger = new HashMap<String, List<Permission>>();
        var recalculated = new AtomicInteger();
        var step = settling(ledger, Map.of(), recalculated);
        var down = new Cleaner(List.of(step.collect(), step), reason -> "").run(ref(new Permission[0]));
        assertEquals(List.of(), down.counts(), "no window and not in the description: nothing says whose it is");
        assertSame(old, manager.permissions.get("early.use"));

        var next = new Permission("early.use", PermissionDefault.OP);
        server.removePermission(next);
        server.addPermission(next);
        ledger.put("target", List.of(next));
        assertEquals(2, inDefaults("early.use"), "the server takes the name out of the table only");

        var report = new Cleaner(List.of(step.settle()), reason -> "").run(ref(new Permission[0]));
        assertFalse(inDefaults(old));
        assertTrue(inDefaults(next));
        assertSame(next, manager.permissions.get("early.use"));
        assertEquals(List.of(new CleanCount("default-permissions", 1)), report.counts());
        assertEquals(1, recalculated.get(), "the engine's recalculation at finish came before this step");
        assertEquals(List.of(), new Cleaner(List.of(step.settle()), reason -> "").run(ref(new Permission[0])).counts(), "idempotent");
        assertEquals(1, recalculated.get());
    }

    @Test
    void aNeverRegisteredObjectThatTheServerAddedByNameDoesNotPileUp() {
        var server = server();
        var old = new Permission("early.*", PermissionDefault.OP);
        server.addPermission(old);
        for (var reload = 0; reload < 3; reload++) {
            var recalculated = new AtomicInteger();
            var step = settling(Map.of(), Map.of(), recalculated);
            new Cleaner(List.of(step.collect(), step), reason -> "").run(ref(new Permission[0]));
            var next = new Permission("early.*", PermissionDefault.OP);
            if (server.getPermission(next.getName()) == null) server.addPermission(next);
            // What Permission.addParent and recalculatePermissibles call for the new object.
            server.recalculatePermissionDefaults(next);
            assertEquals(2, inDefaults("early.*"), "the server looks the registration up by name");

            var report = new Cleaner(List.of(step.settle()), reason -> "").run(ref(new Permission[0]));
            assertFalse(inDefaults(next));
            assertTrue(inDefaults(old));
            assertSame(old, manager.permissions.get("early.*"), "still registered: it stays");
            assertEquals(List.of(new CleanCount("default-permissions", 1)), report.counts());
            assertEquals(1, recalculated.get());
        }
        assertEquals(1, inDefaults("early.*"));
    }

    @Test
    void atFinishOnlyWhatThisOperationMadeDoubleGoes() {
        var server = server();
        var registered = new Permission("other.use", PermissionDefault.OP);
        server.addPermission(registered);
        var doubleBefore = new Permission("other.use", PermissionDefault.OP);
        manager.defaultPerms.get(true).add(doubleBefore);
        var gone = new Permission("other.gone", PermissionDefault.OP);
        server.addPermission(gone);
        var theirs = new Permission("their.use", PermissionDefault.OP);
        server.addPermission(theirs);
        var theirNext = new Permission("their.use", PermissionDefault.OP);
        var kept = new Permission("kept.use", PermissionDefault.OP);
        server.addPermission(kept);
        var keptDouble = new Permission("kept.use", PermissionDefault.OP);
        var recalculated = new AtomicInteger();
        var step = settling(Map.of(), Map.of("target", List.of(theirNext, keptDouble)), recalculated);
        new Cleaner(List.of(step.collect(), step), reason -> "").run(ref(new Permission[0]));

        server.removePermission("other.gone");
        server.removePermission(theirNext);
        server.addPermission(theirNext);
        server.recalculatePermissionDefaults(keptDouble);

        var report = new Cleaner(List.of(step.settle()), reason -> "").run(ref(new Permission[0]));
        assertTrue(inDefaults(doubleBefore), "double before the operation: not of this operation");
        assertTrue(inDefaults(gone), "removed and not registered again: nothing says that it was the target's");
        assertTrue(inDefaults(theirs), "the window of another plugin claims the object that has the name now");
        assertTrue(inDefaults(keptDouble), "the window of another plugin claims the object");
        assertEquals(List.of(), report.counts());
        assertEquals(0, recalculated.get());

        var alone = settling(Map.of(), Map.of(), recalculated);
        var unknown = new Cleaner(List.of(alone.settle()), reason -> "").run(ref(new Permission[0]));
        assertEquals(List.of(), unknown.counts(), "without the step before the disable nothing is known, so nothing goes");
    }
}
