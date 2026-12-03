package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.testkit.FakeConfigState;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static kr.hirest.plugman.core.model.Reason.of;
import static kr.hirest.plugman.core.plan.PlanTestKit.await;
import static kr.hirest.plugman.core.plan.PlanTestKit.id;
import static kr.hirest.plugman.core.plan.PlanTestKit.ids;
import static kr.hirest.plugman.core.plan.PlanTestKit.names;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlannerTest {
    private static final OpOptions LINKED = new OpOptions(false, false, DependentsMode.LINKED);
    private static final OpOptions REQUIRED_ONLY = new OpOptions(false, false, DependentsMode.REQUIRED_ONLY);
    private static final OpOptions OFF = new OpOptions(false, false, DependentsMode.OFF);
    private static final OpOptions ALL = new OpOptions(false, false, DependentsMode.ALL);
    private static final OpOptions FORCE = new OpOptions(false, true, DependentsMode.LINKED);
    private static final OpOptions DATA = new OpOptions(true, false, DependentsMode.LINKED);

    /**
     * Rollback facts as the test sets them.
     */
    private static final class Stored implements StoredJars {
        final Map<PluginId, StoredInfo> running = new HashMap<>();
        final Map<PluginId, Reason> missing = new HashMap<>();

        @Override
        public Optional<StoredInfo> running(PluginId id) {
            return Optional.ofNullable(running.get(id));
        }

        @Override
        public Optional<Reason> missing(PluginId id) {
            return Optional.ofNullable(missing.get(id));
        }

        @Override
        public Path origin(PluginInfo info) {
            return info.jar();
        }
    }

    @TempDir
    Path root;
    private FakePlatform platform;
    private Planner planner;
    private Stored stored;
    private FakeConfigState config;

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        stored = new Stored();
        config = new FakeConfigState();
        planner = new Planner(platform, new PluginFiles(platform), stored, config);
    }

    /**
     * Running plugins whose jars are older than the start of the fake server, so nothing looks overwritten.
     */
    private void running(FakePlugin... plugins) throws IOException {
        platform.running(plugins);
        for (var plugin : plugins) Files.setLastModifiedTime(platform.jar(plugin.name()), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
    }

    private Plan plan(Op op, OpOptions options, String... targets) throws Throwable {
        return await(platform, planner.plan(op, ids(targets), false, options));
    }

    private Plan planAll(Op op, OpOptions options) throws Throwable {
        return await(platform, planner.plan(op, List.of(), true, options));
    }

    private static FakePlugin p(String name) {
        return FakePlugin.of(name);
    }

    private static boolean has(Plan plan, MessageKey key, Object... args) {
        return plan.risks().contains(of(key, args));
    }

    private static Reason refusal(Plan plan) {
        return plan.refusal().orElseThrow(() -> new AssertionError("no refusal, risks " + plan.risks()));
    }

    private static List<String> skippedNames(Plan plan) {
        return plan.skipped().stream().map(s -> s.id().name()).toList();
    }

    // ---- shape of a plan ----

    @Test
    void aSinglePluginIsPlannedAloneAndNothingIsTouched() throws Throwable {
        running(p("A"), p("B"));
        var before = listing();
        var plan = plan(Op.RELOAD, LINKED, "A");
        assertEquals(List.of("A"), names(plan.unloadOrder()));
        assertEquals(List.of("A"), names(plan.loadOrder()));
        assertEquals(Map.of(id("A"), platform.jar("A")), plan.jars());
        assertTrue(plan.refusal().isEmpty() && plan.risks().isEmpty() && plan.skipped().isEmpty(), plan.risks().toString());
        assertEquals(64, plan.fingerprint().length());
        assertEquals(before, listing(), "the folders are as they were");
        for (var line : platform.log().lines()) {
            assertTrue(line.startsWith("descriptor ") || line.startsWith("inspect ") || line.startsWith("users "), "only reads: " + line);
        }
        platform.assertClean();
    }

    private List<String> listing() throws IOException {
        try (var files = Files.walk(root)) {
            return files.map(f -> root.relativize(f) + ":" + (Files.isRegularFile(f) ? sizeAndTime(f) : "dir")).sorted().toList();
        }
    }

    private static String sizeAndTime(Path file) {
        try {
            return Files.size(file) + "@" + Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return "?";
        }
    }

    @Test
    void aDiamondReloadsInDependencyOrderAndUnloadsInReverse() throws Throwable {
        running(p("A"), p("B").required("A"), p("C").required("A"), p("D").required("B", "C"));
        var plan = plan(Op.RELOAD, LINKED, "A");
        assertEquals(List.of("A", "B", "C", "D"), names(plan.loadOrder()));
        assertEquals(List.of("D", "C", "B", "A"), names(plan.unloadOrder()));
        assertEquals(List.of("A", "B", "C", "D"), names(plan.jars().keySet()));
    }

    @Test
    void cyclesAreReportedWithTheirPath() throws Throwable {
        running(p("A").required("B"), p("B").required("A"), p("C").required("D"), p("D").required("E"), p("E").required("C"));
        assertTrue(has(plan(Op.RELOAD, LINKED, "A"), MessageKey.RISK_CYCLE, "A -> B -> A"));
        assertTrue(has(plan(Op.RELOAD, LINKED, "C"), MessageKey.RISK_CYCLE, "C -> D -> E -> C"));
    }

    @Test
    void providedNamesAndCaseDoNotHideADependent() throws Throwable {
        running(p("Vault").provides("Economy"), p("Shop").required("economy"), p("Bank").optional("VAULT"));
        var plan = plan(Op.RELOAD, ALL, "Vault");
        assertEquals(List.of("Vault", "Shop", "Bank"), names(plan.loadOrder()));
    }

    @Test
    void loadBeforeOrdersTheLoadWithoutPullingAnyoneIn() throws Throwable {
        running(p("B"), p("A").loadBefore("B"));
        assertEquals(List.of("A", "B"), names(plan(Op.RELOAD, LINKED, "B", "A").loadOrder()));
        assertEquals(List.of("A"), names(plan(Op.RELOAD, ALL, "A").loadOrder()));
    }

    // ---- who comes along ----

    private void mixedUsers() throws IOException {
        running(p("A"), p("B").required("A"), p("C").optional("A"), p("D").optional("A"), p("E"), p("F"));
        platform.linkage().link("D", "A", "package", false).link("E", "A", "class", true).link("F", "A", "package", false);
    }

    @Test
    void theFourModes() throws Throwable {
        mixedUsers();
        var linked = plan(Op.RELOAD, LINKED, "A");
        assertEquals(List.of("A", "B", "D", "E"), names(linked.loadOrder()));
        assertTrue(has(linked, MessageKey.RISK_UNDECLARED, "E", "A"));
        assertTrue(has(linked, MessageKey.RISK_MAYBE_LINKED, "F", "A"));
        var requiredOnly = plan(Op.RELOAD, REQUIRED_ONLY, "A");
        assertEquals(List.of("A", "B"), names(requiredOnly.loadOrder()));
        assertTrue(has(requiredOnly, MessageKey.RISK_LEFT_RUNNING, "D") && has(requiredOnly, MessageKey.RISK_LEFT_RUNNING, "E"));
        var off = plan(Op.RELOAD, OFF, "A");
        assertEquals(List.of("A"), names(off.loadOrder()));
        assertTrue(has(off, MessageKey.RISK_LEFT_RUNNING, "B"), "OFF leaves a required user running and says so");
        var everything = plan(Op.RELOAD, ALL, "A");
        assertEquals(List.of("A", "B", "C", "D", "E"), names(everything.loadOrder()));
        assertTrue(has(everything, MessageKey.RISK_MAYBE_LINKED, "F", "A"), "not exact: a risk only");
    }

    @Test
    void anExactUndeclaredUserLoadsAfterItsTargetEvenWhenListedFirst() throws Throwable {
        running(p("U"), p("T"));
        platform.linkage().link("U", "T", "class", true);
        assertEquals(List.of("T", "U"), names(plan(Op.RELOAD, LINKED, "T").loadOrder()));
    }

    @Test
    void protectedPluginsRefuseOrStay() throws Throwable {
        running(p("A"), p("P").required("A"), p("Q").optional("A"), p("R"));
        platform.protect("P", "Q", "R");
        assertEquals(of(MessageKey.ERROR_IGNORED, "R"), refusal(plan(Op.RELOAD, LINKED, "R")));
        assertTrue(plan(Op.RELOAD, LINKED, "R").loadOrder().isEmpty());
        var blocked = plan(Op.RELOAD, LINKED, "A");
        assertEquals(of(MessageKey.REFUSED_PROTECTED_DEPENDENT, "P"), refusal(blocked));
        assertEquals(List.of("A"), names(blocked.loadOrder()), "what is known is still listed");
        platform.log().clear();
        running(p("A2"), p("Q2").optional("A2"));
        platform.protect("Q2");
        var soft = plan(Op.RELOAD, ALL, "A2");
        assertTrue(soft.refusal().isEmpty());
        assertEquals(List.of("Q2"), skippedNames(soft));
        assertEquals(of(MessageKey.SKIP_PROTECTED), soft.skipped().get(0).reason());
    }

    @Test
    void unloadNeedsForceWhenOthersUseThePlugin() throws Throwable {
        running(p("A"), p("B").required("A"), p("C"));
        var refused = plan(Op.UNLOAD, LINKED, "A");
        assertEquals(of(MessageKey.REFUSED_HAS_DEPENDENTS, "B"), refusal(refused));
        assertEquals(List.of("B", "A"), names(refused.unloadOrder()));
        var off = plan(Op.UNLOAD, OFF, "A");
        assertEquals(of(MessageKey.REFUSED_HAS_DEPENDENTS, "B"), refusal(off), "the mode does not weaken the guard");
        var forced = plan(Op.UNLOAD, FORCE, "A");
        assertTrue(forced.refusal().isEmpty());
        assertEquals(List.of("B", "A"), names(forced.unloadOrder()));
        assertTrue(forced.loadOrder().isEmpty() && forced.jars().isEmpty());
        assertTrue(plan(Op.UNLOAD, LINKED, "C").refusal().isEmpty());
        assertEquals(List.of("B", "A"), names(plan(Op.DISABLE, FORCE, "A").unloadOrder()));
        assertEquals(of(MessageKey.REFUSED_HAS_DEPENDENTS, "B"), refusal(plan(Op.DISABLE, LINKED, "A")));
    }

    // ---- enable, load, targets ----

    @Test
    void enableNeedsItsDisabledDependenciesAndRefusesAnEnabledPlugin() throws Throwable {
        running(p("On"));
        platform.disabled(p("X").required("Y")).disabled(p("Y"));
        assertEquals(of(MessageKey.REFUSED_MISSING_DEPENDENCY, "Y"), refusal(plan(Op.ENABLE, LINKED, "X")));
        var both = plan(Op.ENABLE, LINKED, "X", "Y");
        assertTrue(both.refusal().isEmpty());
        assertEquals(List.of("Y", "X"), names(both.loadOrder()));
        assertEquals(of(MessageKey.ENABLE_ALREADY_ENABLED, "On"), refusal(plan(Op.ENABLE, LINKED, "On")));
        assertEquals(of(MessageKey.DISABLE_ALREADY_DISABLED, "X"), refusal(plan(Op.DISABLE, LINKED, "X")));
    }

    @Test
    void unknownTargetsAndASelfCheckThatFailedAreRefusedButStillReadable() throws Throwable {
        running(p("A"));
        assertEquals(of(MessageKey.REFUSED_NOT_FOUND, "Ghost"), refusal(plan(Op.RELOAD, LINKED, "Ghost")));
        platform.selfCheck(new SelfCheck(false, List.of("Foo#bar"), List.of(), "x"));
        var plan = plan(Op.RELOAD, LINKED, "A");
        assertEquals(of(MessageKey.ERROR_SELF_CHECK, "Foo#bar"), refusal(plan));
        assertEquals(List.of("A"), names(plan.loadOrder()));
    }

    @Test
    void loadFindsAFileByNameOrFileAndRefusesTheRest() throws Throwable {
        running(p("A"));
        FakePlugin.of("Foo").required("A").write(platform.pluginsDirectory().resolve("renamed.jar"));
        FakePlugin.of("Bar").required("Nope").write(platform.pluginsDirectory().resolve("bar.jar"));
        FakePlugin.of("Clash").provides("A").write(platform.pluginsDirectory().resolve("clash.jar"));
        var plan = await(platform, planner.planLoad("Foo", LINKED));
        assertTrue(plan.refusal().isEmpty());
        assertEquals(List.of("Foo"), names(plan.loadOrder()));
        assertTrue(plan.unloadOrder().isEmpty());
        assertEquals(Map.of(id("Foo"), platform.pluginsDirectory().resolve("renamed.jar")), plan.jars());
        assertEquals(plan.jars(), await(platform, planner.planLoad("renamed.jar", LINKED)).jars());
        assertEquals(of(MessageKey.LOAD_ALREADY_LOADED, "A"), refusal(await(platform, planner.planLoad("A", LINKED))));
        assertEquals(of(MessageKey.LOAD_CANNOT_FIND, "Nope"), refusal(await(platform, planner.planLoad("Nope", LINKED))));
        assertEquals(of(MessageKey.REFUSED_MISSING_DEPENDENCY, "Nope"), refusal(await(platform, planner.planLoad("Bar", LINKED))));
        assertEquals(of(MessageKey.REFUSED_NAME_TAKEN, "A", "A"), refusal(await(platform, planner.planLoad("Clash", LINKED))), "a provided name that a plugin owns");
    }

    // ---- jars and findings ----

    @Test
    void jarProblemsRefuse() throws Throwable {
        running(p("Dup"), p("Gone"), p("Swapped"), p("Broken"), p("New"));
        FakePlugin.of("Dup").version("2").write(platform.pluginsDirectory().resolve("Dup-2.jar"));
        Files.delete(platform.jar("Gone"));
        FakePlugin.of("Other").write(platform.jar("Swapped"));
        Files.writeString(platform.jar("Broken"), "not a zip");
        FakePlugin.of("New").classVersion(70).write(platform.jar("New"));
        assertEquals(of(MessageKey.REFUSED_DUPLICATE_JAR, "Dup-2.jar, Dup.jar"), refusal(plan(Op.RELOAD, LINKED, "Dup")));
        assertEquals(of(MessageKey.REFUSED_JAR_MISSING, "Gone"), refusal(plan(Op.RELOAD, LINKED, "Gone")));
        assertEquals(of(MessageKey.REFUSED_NAME_MISMATCH, "Swapped", "Other"), refusal(plan(Op.RELOAD, LINKED, "Swapped")));
        assertEquals(of(MessageKey.REFUSED_JAR_INVALID, "Broken.jar", of(MessageKey.REASON_DAMAGED)), refusal(plan(Op.RELOAD, LINKED, "Broken")));
        assertEquals(of(MessageKey.REFUSED_JAR_INVALID, "New.jar", of(MessageKey.REASON_CLASS_VERSION, "70", "69")), refusal(plan(Op.RELOAD, LINKED, "New")));
        assertTrue(plan(Op.UNLOAD, LINKED, "Gone").refusal().isEmpty(), "a missing jar does not stop an unload");
    }

    @Test
    void registryTagsAndOtherFindingsFollowForceAndData() throws Throwable {
        running(p("Reg").finding(Feature.REGISTRY, Support.FORCE_ONLY, "enchantment"), p("Tags").finding(Feature.TAGS, Support.NEEDS_DATA, "tag"),
            p("Gen").finding(Feature.WORLD_GENERATOR, Support.FORCE_ONLY, "world_nether"), p("Rst").finding(Feature.DATAPACK_REGISTRY, Support.REFUSED, "x"));
        assertEquals(of(MessageKey.REFUSED_REGISTRY, "Reg"), refusal(plan(Op.RELOAD, LINKED, "Reg")));
        var forced = plan(Op.RELOAD, FORCE, "Reg");
        assertTrue(forced.refusal().isEmpty());
        assertEquals(Support.FORCE_ONLY, forced.findings().get(0).support());
        assertTrue(has(forced, MessageKey.RISK_REGISTRY_STAYS, "Reg"));
        var noData = plan(Op.RELOAD, LINKED, "Tags");
        assertTrue(noData.refusal().isEmpty());
        assertEquals(Support.NEEDS_DATA, noData.findings().get(0).support());
        var withData = plan(Op.RELOAD, DATA, "Tags");
        assertEquals(Support.WORKS, withData.findings().get(0).support());
        assertTrue(has(withData, MessageKey.RISK_DATA_PLAYERS) && has(withData, MessageKey.RISK_RAW_COMMANDS));
        assertEquals(of(MessageKey.REFUSED_WORLD_GENERATOR, "Gen", "world_nether"), refusal(plan(Op.RELOAD, LINKED, "Gen")));
        assertTrue(plan(Op.RELOAD, FORCE, "Gen").refusal().isEmpty());
        assertEquals(of(MessageKey.REFUSED_RESTART_NEEDED, "Rst", MessageKey.FEATURE_DATAPACK_REGISTRY), refusal(plan(Op.RELOAD, FORCE, "Rst")));
        assertEquals("Reg", forced.findings().get(0).plugin().name());
        assertEquals("enchantment", forced.findings().get(0).evidence());
    }

    @Test
    void registryEntriesThatExistSinceTheStartAreOnlyARisk() throws Throwable {
        running(p("Reg").finding(Feature.REGISTRY, Support.WORKS, "enchantment"));
        var plan = plan(Op.RELOAD, LINKED, "Reg");
        assertTrue(plan.refusal().isEmpty());
        assertEquals(Support.WORKS, plan.findings().get(0).support());
        assertTrue(has(plan, MessageKey.RISK_REGISTRY_VALUES, "Reg", "enchantment"));
        assertFalse(has(plan, MessageKey.RISK_REGISTRY_STAYS, "Reg"));
        running(p("Pack").finding(Feature.DATAPACK_REGISTRY, Support.WORKS, "enchantment"));
        var pack = plan(Op.RELOAD, LINKED, "Pack");
        assertTrue(pack.refusal().isEmpty());
        assertTrue(has(pack, MessageKey.RISK_REGISTRY_VALUES, "Pack", "enchantment"));
    }

    @Test
    void aPlanTakesTheSnapshotOnceAndAFingerprintNever() throws Throwable {
        running(p("A"), p("B"));
        var plan = plan(Op.RELOAD, LINKED, "A");
        assertEquals(1, platform.planListings());
        platform.tasks().callMain(() -> planner.fingerprintNow(plan, Map.of()));
        assertEquals(1, platform.planListings());
        var before = platform.listings();
        var all = platform.tasks().callMain(() -> planner.measuring().all(List.of(plan, plan, plan), Map.of()));
        assertEquals(List.of(plan.fingerprint(), plan.fingerprint(), plan.fingerprint()), all);
        assertEquals(1, platform.listings() - before, "one listing for all of them");
    }

    @Test
    void anUpdateJarIsChosenInspectedAndFingerprintedWhereverItLies() throws Throwable {
        running(p("A"));
        var update = platform.installUpdate(p("A").version("2.0").finding(Feature.REGISTRY, Support.FORCE_ONLY, "x"));
        assertEquals(of(MessageKey.REFUSED_REGISTRY, "A"), refusal(plan(Op.RELOAD, LINKED, "A")), "the update jar is the one that was inspected");
        var plan = plan(Op.RELOAD, FORCE, "A");
        assertEquals(update, plan.jars().get(id("A")));
        assertTrue(has(plan, MessageKey.RISK_UPDATE_JAR, "A", "A.jar"));
        assertTrue(has(plan, MessageKey.RISK_DATA_MIGRATED, "A"));
        assertTrue(platform.log().lines("inspect").stream().allMatch(line -> line.startsWith("inspect A.jar")));
        assertEquals(plan.fingerprint(), platform.tasks().callMain(() -> planner.fingerprintNow(plan, Map.of())));
        var moved = Files.move(update, platform.jar("A"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        assertEquals(plan.fingerprint(), platform.tasks().callMain(() -> planner.fingerprintNow(plan, Map.of(id("A"), moved))),
            "the same file in the plugins folder has the same fingerprint");
        FakePlugin.of("A").version("2.0-changed").write(moved);
        assertNotEquals(plan.fingerprint(), platform.tasks().callMain(() -> planner.fingerprintNow(plan, Map.of(id("A"), moved))));
    }

    @Test
    void rollbackFactsComeFromTheStoreSeam() throws Throwable {
        running(p("A"), p("B"), p("C"));
        var jar = platform.jar("A");
        stored.running.put(id("A"), new StoredInfo(Hashes.sha256(jar), jar));
        stored.missing.put(id("B"), of(MessageKey.REASON_NOT_CAPTURED));
        stored.running.put(id("C"), new StoredInfo("0".repeat(64), platform.jar("C")));
        var plan = await(platform, planner.plan(Op.RELOAD, List.of(), true, LINKED));
        assertTrue(has(plan, MessageKey.RISK_SAME_JAR, "A"));
        assertTrue(has(plan, MessageKey.RISK_NO_ROLLBACK, "B", of(MessageKey.REASON_NOT_CAPTURED)));
        assertTrue(has(plan, MessageKey.RISK_JAR_OVERWRITTEN, "C"), "the file at the running path is not the stored copy");
        assertFalse(has(plan, MessageKey.RISK_JAR_OVERWRITTEN, "A") || has(plan, MessageKey.RISK_SAME_JAR, "B"));
    }

    @Test
    void aJarTouchedAfterTheStartIsMarkedOverwrittenWithoutAStoredCopy() throws Throwable {
        platform.running(p("A"));
        assertTrue(has(plan(Op.RELOAD, LINKED, "A"), MessageKey.RISK_JAR_OVERWRITTEN, "A"));
    }

    @Test
    void manyLibraryPluginsGetABundleRisk() throws Throwable {
        running(p("A").finding(Feature.LIBRARY_LOADER, Support.WORKS, "l"), p("B").finding(Feature.LIBRARY_LOADER, Support.WORKS, "l"),
            p("C").finding(Feature.LIBRARY_LOADER, Support.WORKS, "l"));
        var plan = planAll(Op.RELOAD, LINKED);
        assertTrue(has(plan, MessageKey.RISK_LIBRARY_BUNDLE, "3") && has(plan, MessageKey.RISK_LIBRARIES, "B"));
    }

    // ---- all ----

    @Test
    void allSkipsInsteadOfRefusingAndFollowsTheSkipsToTheirDependencies() throws Throwable {
        running(p("A"), p("B").required("A"), p("P").required("B"), p("C"), p("Gone"), p("Reg").finding(Feature.REGISTRY, Support.FORCE_ONLY, "x"),
            p("User").required("Gone"), p("Plain"));
        platform.protect("P");
        Files.delete(platform.jar("Gone"));
        var plan = planAll(Op.RELOAD, LINKED);
        assertTrue(plan.refusal().isEmpty());
        assertEquals(List.of("C", "User", "Plain"), names(plan.loadOrder()));
        assertEquals(List.of("A", "B", "P", "Gone", "Reg"), skippedNames(plan));
        var reasons = plan.skipped().stream().collect(java.util.stream.Collectors.toMap(s -> s.id().name(), s -> s.reason()));
        assertEquals(of(MessageKey.SKIP_PROTECTED), reasons.get("P"));
        assertEquals(of(MessageKey.SKIP_DEPENDENT_SKIPPED), reasons.get("B"));
        assertEquals(of(MessageKey.SKIP_DEPENDENT_SKIPPED), reasons.get("A"), "the fix-point reaches the dependency of a skipped dependent");
        assertEquals(of(MessageKey.SKIP_RESTART_NEEDED), reasons.get("Reg"));
        assertEquals(of(MessageKey.SKIP_REFUSED, of(MessageKey.REFUSED_JAR_MISSING, "Gone")), reasons.get("Gone"));
        assertFalse(reasons.containsKey("User"), "a skipped plugin stays loaded, so its users still reload");
    }

    @Test
    void allEnableTakesTheDisabledOnesAndLeavesTheRestAlone() throws Throwable {
        running(p("On"));
        platform.disabled(p("X")).disabled(p("Y").required("X"));
        var plan = planAll(Op.ENABLE, LINKED);
        assertEquals(List.of("X", "Y"), names(plan.loadOrder()));
        assertTrue(plan.skipped().isEmpty());
    }

    @Test
    void aBundleOverTenNeedsConfirm() throws Throwable {
        for (var i = 0; i < 11; i++) running(p("P" + i));
        var plan = planAll(Op.RELOAD, LINKED);
        assertEquals(11, PlanText.members(plan).size());
        assertTrue(PlanText.needsConfirm(plan, all -> List.of(all)));
        assertFalse(PlanText.needsConfirm(plan(Op.RELOAD, LINKED, "P0"), all -> List.of(all)));
        var disable = planAll(Op.DISABLE, LINKED);
        assertTrue(PlanText.needsConfirm(disable, all -> List.of(all)), "one bundle of eleven");
        assertFalse(PlanText.needsConfirm(disable, all -> List.of()), "no big bundle");
    }

    @Test
    void splitGivesConnectedBundlesEachWithItsOwnFingerprint() throws Throwable {
        running(p("A"), p("B").required("A"), p("C"), p("D").required("C"), p("E"));
        platform.protect("E");
        var all = planAll(Op.RELOAD, LINKED);
        var parts = planner.split(all);
        assertEquals(List.of(List.of("A", "B"), List.of("C", "D")), parts.stream().map(part -> names(part.loadOrder())).toList());
        assertEquals(List.of(List.of("B", "A"), List.of("D", "C")), parts.stream().map(part -> names(part.unloadOrder())).toList());
        assertEquals(List.of("E"), skippedNames(parts.get(0)));
        assertTrue(parts.get(1).skipped().isEmpty());
        assertEquals(2, parts.stream().map(Plan::fingerprint).distinct().count());
        for (var part : parts) {
            assertNotEquals(all.fingerprint(), part.fingerprint());
            assertEquals(part.fingerprint(), platform.tasks().callMain(() -> planner.fingerprintNow(part, Map.of())));
            assertEquals(Op.RELOAD, part.op());
        }
        var refused = plan(Op.RELOAD, LINKED, "Ghost");
        assertEquals(List.of(refused), planner.split(refused));
    }

    // ---- fingerprint ----

    @Test
    void theFingerprintIsStableAndChangesWithAnythingThatMatters() throws Throwable {
        running(p("A"), p("B"));
        var first = plan(Op.RELOAD, LINKED, "A");
        assertEquals(first, plan(Op.RELOAD, LINKED, "A"));
        var again = new Planner(platform, new PluginFiles(platform), stored, config);
        assertEquals(first.fingerprint(), await(platform, again.plan(Op.RELOAD, ids("A"), false, LINKED)).fingerprint(), "stable across planners");
        assertEquals(first.fingerprint(), platform.tasks().callMain(() -> planner.fingerprintNow(first, Map.of())));
        config.reloaded();
        var second = plan(Op.RELOAD, LINKED, "A");
        assertNotEquals(first.fingerprint(), second.fingerprint(), "config generation");
        assertNotEquals(first.fingerprint(), platform.tasks().callMain(() -> planner.fingerprintNow(first, Map.of())));
        platform.running(p("Late"));
        var third = plan(Op.RELOAD, LINKED, "A");
        assertNotEquals(second.fingerprint(), third.fingerprint(), "another plugin was loaded");
        Files.setLastModifiedTime(platform.jar("A"), FileTime.from(Instant.parse("2021-01-01T00:00:00Z")));
        assertNotEquals(third.fingerprint(), plan(Op.RELOAD, LINKED, "A").fingerprint(), "the jar changed");
    }

    // ---- order, config, disabled plugins, failures ----

    @Test
    void theUnloadOrderFollowsTheRunningPluginsWhenTheNewVersionDropsADependency() throws Throwable {
        running(p("B").required("A"), p("A"));
        platform.installUpdate(p("B").version("2.0"));
        var plan = plan(Op.RELOAD, LINKED, "A", "B");
        assertEquals(List.of("B", "A"), names(plan.unloadOrder()), "the running B still uses A until it is down");
        assertEquals(List.of("B", "A"), names(plan.loadOrder()), "the new B needs nobody: server order");
    }

    @Test
    void theLoadOrderFollowsTheNewJarsWhenTheNewVersionAddsADependency() throws Throwable {
        running(p("B"), p("A"));
        platform.installUpdate(p("B").version("2.0").required("A"));
        var plan = plan(Op.RELOAD, LINKED, "B", "A");
        assertEquals(List.of("A", "B"), names(plan.unloadOrder()), "the running B does not use A");
        assertEquals(List.of("A", "B"), names(plan.loadOrder()), "the new B needs A");
    }

    @Test
    void bundlesStayTogetherWhenOnlyTheRunningOrOnlyTheNewPluginsNeedEachOther() throws Throwable {
        running(p("B").required("A"), p("A"), p("C"), p("D"), p("E"));
        platform.installUpdate(p("B").version("2.0"));
        platform.installUpdate(p("D").version("2.0").required("C"));
        var parts = planner.split(planAll(Op.RELOAD, LINKED));
        var bundles = parts.stream().map(part -> Set.copyOf(names(part.unloadOrder()))).toList();
        assertEquals(Set.of(Set.of("A", "B"), Set.of("C", "D"), Set.of("E")), Set.copyOf(bundles));
        assertEquals(List.of("B", "A"), names(parts.get(bundles.indexOf(Set.of("A", "B"))).unloadOrder()));
        assertTrue(parts.stream().allMatch(part -> part.all() && part.targets().isEmpty()));
    }

    @Test
    void aBlockedConfigRefusesButTheRestIsStillListed() throws Throwable {
        running(p("A"));
        var why = of(MessageKey.ERROR_CONFIG_UNREADABLE, "bad yaml");
        config.block(why);
        var plan = plan(Op.RELOAD, LINKED, "A");
        assertEquals(why, refusal(plan));
        assertEquals(List.of("A"), names(plan.loadOrder()));
    }

    @Test
    void reloadOfADisabledPluginIsPlannedLikeAnEnable() throws Throwable {
        running(p("On"));
        platform.disabled(p("Off"));
        var plan = plan(Op.RELOAD, LINKED, "Off");
        assertTrue(plan.refusal().isEmpty());
        assertEquals(List.of("Off"), names(plan.unloadOrder()));
        assertEquals(List.of("Off"), names(plan.loadOrder()));
        assertTrue(platform.log().lines("users").isEmpty(), "a dead plugin has no users to look for");
    }

    @Test
    void aNewDependencyIsARiskForPaperPluginsThatStayLoaded() throws Throwable {
        running(p("A"), p("M"), p("U").required("M"));
        platform.installUpdate(p("M").version("2.0").required("A"));
        assertTrue(has(plan(Op.RELOAD, OFF, "M"), MessageKey.RISK_NEW_DEPENDENCY, "M", "A"), "U stays loaded");
        assertFalse(has(plan(Op.RELOAD, LINKED, "M"), MessageKey.RISK_NEW_DEPENDENCY, "M", "A"), "U is reloaded with M");
    }

    private Planner plannerWith(String method, Object replacement) {
        Platform proxy = (Platform) Proxy.newProxyInstance(Platform.class.getClassLoader(), new Class<?>[]{Platform.class}, (self, m, args) -> {
            if (m.getName().equals(method)) return replacement;
            try {
                return m.invoke(platform, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        return new Planner(proxy, new PluginFiles(proxy), stored, config);
    }

    @Test
    void aFailingLinkageOrInspectorIsARefusalAndNeverAFailedFuture() throws Throwable {
        running(p("A"), p("B").required("A"));
        Linkage broken = (target, jar, candidates) -> CompletableFuture.failedFuture(new IllegalStateException("boom"));
        var viaLinkage = await(platform, plannerWith("linkage", broken).plan(Op.RELOAD, ids("A"), false, LINKED));
        assertEquals(of(MessageKey.ERROR_INTERNAL, "boom"), refusal(viaLinkage));
        var real = platform.inspector();
        JarInspector bad = new JarInspector() {
            @Override
            public JarDescriptor descriptor(Path jar) throws IOException {
                return real.descriptor(jar);
            }

            @Override
            public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) {
                throw new IllegalStateException("bang");
            }
        };
        var viaInspector = await(platform, plannerWith("inspector", bad).plan(Op.RELOAD, ids("B"), false, LINKED));
        assertEquals(of(MessageKey.ERROR_INTERNAL, "bang"), refusal(viaInspector));
    }
}
