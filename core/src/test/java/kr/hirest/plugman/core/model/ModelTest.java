package kr.hirest.plugman.core.model;

import kr.hirest.plugman.core.util.Copies;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelTest {
    private static final PluginId A = new PluginId("A");

    @Test
    void pluginIdIgnoresCase() {
        assertEquals(new PluginId("ViaVersion"), new PluginId("viaVERSION"));
        assertEquals(new PluginId("ViaVersion").hashCode(), new PluginId("viaVERSION").hashCode());
        assertNotEquals(new PluginId("ViaVersion"), new PluginId("ViaRewind"));
        assertEquals("ViaVersion", new PluginId("ViaVersion").toString());
    }

    @Test
    void pluginIdDoesNotDependOnTheLocale() {
        var locale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            assertEquals(new PluginId("TITLE"), new PluginId("title"));
        } finally {
            Locale.setDefault(locale);
        }
    }

    @Test
    void pluginIdNeedsAName() {
        assertThrows(NullPointerException.class, () -> new PluginId(null));
        assertThrows(IllegalArgumentException.class, () -> new PluginId(" "));
    }

    @Test
    void recordsRejectNulls() {
        assertThrows(NullPointerException.class, () -> new Skip(A, null));
        assertThrows(NullPointerException.class, () -> new CleanCount(null, 1));
        assertThrows(NullPointerException.class, () -> new FeatureFinding(null, Feature.TAGS, Support.WORKS, "x"));
        assertThrows(NullPointerException.class, () -> new OpOptions(false, false, null));
        assertThrows(NullPointerException.class, () -> new Reason(MessageKey.ERROR_IGNORED, Arrays.asList((String) null)));
    }

    @Test
    void reasonNeedsTheRightNumberOfArguments() {
        assertEquals(List.of("A"), new Reason(MessageKey.ERROR_IGNORED, List.of("A")).args());
        assertThrows(IllegalArgumentException.class, () -> new Reason(MessageKey.ERROR_IGNORED, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Reason(MessageKey.ERROR_STOPPING, List.of("A")));
    }

    @Test
    void reasonsTakeTextsKeysAndReasons() {
        var inner = Reason.of(MessageKey.RISK_SAME_JAR, "A");
        var outer = Reason.of(MessageKey.DRYRUN_SKIP, "A", inner);
        assertEquals(new Reason(MessageKey.DRYRUN_SKIP, List.of("A", Reason.of(MessageKey.RISK_SAME_JAR, "A"))), outer);
        assertEquals(outer.hashCode(), Reason.of(MessageKey.DRYRUN_SKIP, "A", Reason.of(MessageKey.RISK_SAME_JAR, "A")).hashCode());
        assertEquals(List.of(MessageKey.STEP_LOAD), Reason.of(MessageKey.DRYRUN_RISK, MessageKey.STEP_LOAD).args());
        assertThrows(IllegalArgumentException.class, () -> Reason.of(MessageKey.DRYRUN_RISK, MessageKey.RISK_SAME_JAR));
        assertThrows(IllegalArgumentException.class, () -> Reason.of(MessageKey.DRYRUN_RISK, 5));
        assertThrows(IllegalArgumentException.class, () -> Reason.of(MessageKey.DRYRUN_RISK, "A", "B"));
        assertThrows(NullPointerException.class, () -> Reason.of(MessageKey.DRYRUN_RISK, (Object) null));
    }

    @Test
    void recordsCopyTheirCollections() {
        var order = new ArrayList<>(List.of(A));
        var jars = new HashMap<>(java.util.Map.of(A, Path.of("a.jar")));
        var plan = new Plan(Op.RELOAD, order, false, new OpOptions(false, false, DependentsMode.LINKED), order, order, jars,
            List.of(), List.of(), List.of(), Optional.empty(), "f");
        order.clear();
        jars.clear();
        assertEquals(List.of(A), plan.loadOrder());
        assertEquals(List.of(A), plan.targets());
        assertEquals(Path.of("a.jar"), plan.jars().get(new PluginId("a")));
        assertThrows(UnsupportedOperationException.class, () -> plan.unloadOrder().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.jars().clear());
    }

    @Test
    void aPlanHasTargetsUnlessItIsForAllOrRefused() {
        var refusal = Optional.of(Reason.of(MessageKey.REFUSED_NOT_FOUND, "A"));
        assertEquals(List.of(), plan(List.of(), true, Optional.empty()).targets());
        assertEquals(List.of(), plan(List.of(), true, refusal).targets());
        assertEquals(List.of(), plan(List.of(), false, refusal).targets());
        assertEquals(List.of(A), plan(List.of(A), false, refusal).targets());
        assertEquals(List.of(A), plan(List.of(A), false, Optional.empty()).targets());
        assertThrows(IllegalArgumentException.class, () -> plan(List.of(), false, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> plan(List.of(A), true, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> plan(List.of(A), true, refusal));
        assertThrows(NullPointerException.class, () -> plan(null, true, Optional.empty()));
    }

    private static Plan plan(List<PluginId> targets, boolean all, Optional<Reason> refusal) {
        return new Plan(Op.RELOAD, targets, all, new OpOptions(false, false, DependentsMode.LINKED), List.of(), List.of(),
            java.util.Map.of(), List.of(), List.of(), List.of(), refusal, "f");
    }

    @Test
    void copiesKeepTheOrder() {
        var names = List.of("z", "b", "y", "a", "x", "c", "w");
        assertEquals(names, new ArrayList<>(Copies.set(new LinkedHashSet<>(names), "names")));
        var map = new LinkedHashMap<String, Integer>();
        names.forEach(name -> map.put(name, 1));
        assertEquals(names, new ArrayList<>(Copies.map(map, "map").keySet()));
        map.put("null", null);
        assertThrows(NullPointerException.class, () -> Copies.map(map, "map"));
    }

    @Test
    void messageKeysAreFoundByPath() {
        for (var key : MessageKey.values()) assertEquals(Optional.of(key), MessageKey.byPath(key.path()));
        assertTrue(MessageKey.byPath("no.such.key").isEmpty());
    }

    @Test
    void enumsHaveEveryValueOfTheContract() {
        assertEquals(25, Feature.values().length);
        assertEquals(Feature.LOGIN_PATH, Feature.values()[Feature.PERMISSION_PROVIDER.ordinal() + 1]);
        assertEquals(15, Step.values().length);
        assertEquals(Step.QUIET, Step.values()[Step.LOAD.ordinal() - 1]);
        assertEquals(6, Outcome.values().length);
        assertEquals(Set.of(Support.WORKS, Support.NEEDS_DATA, Support.FORCE_ONLY, Support.REFUSED), Set.of(Support.values()));
    }
}
