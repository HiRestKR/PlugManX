package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.core.util.Hashes;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * An engine over plugins in memory that checks how it is used. A broken rule throws an {@link AssertionError} and is
 * remembered for {@link FakePlatform#assertClean()}:
 * <ul>
 * <li>everything but {@code prepare} is called on the fake main thread, {@code prepare} off it;
 * <li>a prepared jar is loaded (also when the load fails) or discarded exactly once;
 * <li>a prepared jar still has the same bytes when it is loaded;
 * <li>after an enabled plugin was taken down, nothing is loaded in the same operation until {@code quiet} was true for it
 *     or 40 ticks have passed;
 * <li>{@code Hooks.before}, {@code finishOperation} and {@code Hooks.after} come exactly once per operation, in this
 *     order; nothing is loaded or unloaded between the last two; operations do not overlap;
 * <li>{@code Hooks.askUnload} comes before {@code Hooks.before}, {@code collectState} after it, both only for plugins that
 *     are enabled;
 * <li>{@code quiet} is asked at most once per tick and plugin;
 * <li>what was begun is completed or withdrawn in the same tick, and neither unloaded nor disabled; nothing is asked for
 *     quiet, reloaded or finished while a plugin is begun;
 * <li>{@code dataReload} comes at most once per operation and after a successful load, and no other call than
 *     {@code quiet} is made while it runs; it is never called on Velocity.
 * </ul>
 * A test that uses the engine without hooks ends its operation with {@link FakePlatform#endOperation()}. Counts go into tickets and reports; only a failed load counts in {@code StepRecorder.clean}.
 */
public final class FakeEngine implements Engine {
    private static final Set<Step> DOWN_STEPS = EnumSet.of(Step.DISABLE, Step.CLEAN, Step.VERIFY_CLEAN);
    private static final int QUIET_TICKS = 40;
    private static final Set<Step> UP_STEPS = EnumSet.of(Step.LOAD, Step.ENABLE, Step.COMMANDS);

    /**
     * A plugin between begin and complete.
     */
    private record BegunPlugin(Prepared jar, OpOptions options, FakeLoader loader, long tick) {
    }

    private enum Phase { IDLE, OPEN, FINISHED }

    /**
     * A jar that was prepared, and how often it was used.
     */
    public static final class Prepared implements PreparedJar {
        private final Path jar;
        private final FakePlugin plugin;
        private final String hash;
        private int loads;
        private int discards;

        private Prepared(Path jar, FakePlugin plugin, String hash) {
            this.jar = jar;
            this.plugin = plugin;
            this.hash = hash;
        }

        @Override
        public Path jar() {
            return jar;
        }

        @Override
        public JarDescriptor descriptor() {
            return plugin.descriptor();
        }

        public int loads() {
            return loads;
        }

        public int discards() {
            return discards;
        }

        @Override
        public String toString() {
            return plugin.name() + " " + plugin.version() + " (" + jar.getFileName() + ")";
        }
    }

    /**
     * How a step fails. Without further settings: once, for every version, with the {@link Left} that fits the step.
     */
    public static final class FailureScript {
        private final Step step;
        private final PluginId id;
        private Left left;
        private List<String> residues = List.of();
        private String version;
        private int times = 1;
        private RuntimeException unchecked;

        private FailureScript(Step step, PluginId id) {
            this.step = step;
            this.id = id;
            left = switch (step) {
                case CLEAN, VERIFY_CLEAN -> Left.DISABLED_LISTED;
                case LOAD, ENABLE, COMMANDS -> Left.REMOVED;
                default -> Left.INTACT;
            };
        }

        /**
         * Only for DISABLE, CLEAN and VERIFY_CLEAN: a failed load always leaves nothing, anything else leaves all.
         */
        public FailureScript left(Left left) {
            if (!DOWN_STEPS.contains(step)) throw new IllegalArgumentException("the contract fixes what " + step + " leaves");
            this.left = left;
            return this;
        }

        public FailureScript residues(String... residues) {
            this.residues = List.of(residues);
            return this;
        }

        /**
         * Only when the plugin has this version, for example to let the new jar fail and the old one work.
         */
        public FailureScript version(String version) {
            this.version = version;
            return this;
        }

        public FailureScript times(int times) {
            this.times = times;
            return this;
        }

        public FailureScript always() {
            return times(Integer.MAX_VALUE);
        }

        /**
         * Throws this instead of an {@link EngineException}, as an engine with a defect would.
         */
        public FailureScript unchecked(RuntimeException failure) {
            unchecked = failure;
            return this;
        }
    }

    private final FakePlatform platform;
    private final FakeTasks tasks;
    private final VirtualClock clock;
    private final Violations violations;
    private final CallLog log;
    private final List<Prepared> prepared = new ArrayList<>();
    private final List<FailureScript> failures = new ArrayList<>();
    private final Map<Step, Duration> costs = new EnumMap<>(Step.class);
    private final Map<Step, Duration> pluginCosts = new EnumMap<>(Step.class);
    private final Map<PluginId, List<Boolean>> quiet = new HashMap<>();
    private final Map<PluginId, Long> quietAsked = new HashMap<>();
    private final Map<PluginId, Long> notQuiet = new LinkedHashMap<>();
    private final Set<PluginId> held = new HashSet<>();
    private final Map<PluginId, List<Runnable>> waiting = new HashMap<>();
    private final Map<PluginId, List<CleanCount>> cleaned = new HashMap<>();
    private final Map<PluginId, BegunPlugin> begun = new LinkedHashMap<>();
    private final Map<String, Runnable> during = new HashMap<>();
    private final Set<PluginId> leaking = new HashSet<>();
    private final List<ClassLoader> leaked = new ArrayList<>();
    private FinishReport finishReport = new FinishReport(List.of(), 0, 0);
    private List<CleanCount> dataReport = List.of();
    private boolean staged;
    private boolean holdData;
    private Runnable dataWaiting;
    private boolean dataRunning;
    private boolean finishMayInterruptData;
    private boolean mayLoadUnquiet;
    private boolean dataDone;
    private boolean somethingLoaded;
    private boolean hooked;
    private int finishes;
    private Phase phase = Phase.IDLE;
    private int warmCalls;
    private RuntimeException warmFailure;

    FakeEngine(FakePlatform platform, FakeTasks tasks, VirtualClock clock, Violations violations, CallLog log) {
        this.platform = platform;
        this.tasks = tasks;
        this.clock = clock;
        this.violations = violations;
        this.log = log;
        staged = platform.kind() != PluginKind.VELOCITY;
    }

    // ---- scripts ----

    /**
     * Whether bundles load in two phases. True for a server, false for a proxy, unless a test says otherwise.
     */
    public FakeEngine staged(boolean value) {
        staged = value;
        return this;
    }

    /**
     * What the code of this plugin does in DISABLE, LOAD (constructor and onLoad) or ENABLE, once.
     */
    public FakeEngine during(Step step, String plugin, Runnable code) {
        during.put(step + " " + new PluginId(plugin), code);
        return this;
    }

    /**
     * Lets a step of a plugin fail: PREPARE; DISABLE, CLEAN, VERIFY_CLEAN (unload and disable); LOAD, ENABLE, COMMANDS.
     */
    public FailureScript failOn(Step step, String plugin) {
        if (step != Step.PREPARE && !DOWN_STEPS.contains(step) && !UP_STEPS.contains(step))
            throw new IllegalArgumentException("not a step of one plugin: " + step);
        return addFailure(new FailureScript(step, new PluginId(plugin)));
    }

    public FailureScript failData() {
        return addFailure(new FailureScript(Step.DATA, PluginId.OPERATION));
    }

    /**
     * finishOperation has no checked exception, so this stands for a defect of the engine.
     */
    public FailureScript failFinish(RuntimeException failure) {
        return addFailure(new FailureScript(Step.FINISH, PluginId.OPERATION)).unchecked(failure);
    }

    /**
     * For a shutdown of PlugManX alone: the operation is finished although the data reload still runs (K23).
     */
    public FakeEngine finishMayInterruptData() {
        finishMayInterruptData = true;
        return this;
    }

    /**
     * For a shutdown of PlugManX alone: a plugin that is not quiet yet is loaded, because nothing can wait any more (K23b).
     */
    public FakeEngine mayLoadUnquiet() {
        mayLoadUnquiet = true;
        return this;
    }

    /**
     * Main-thread time that PlugManX itself spends in a step.
     */
    public FakeEngine cost(Step step, Duration duration) {
        costs.put(step, duration);
        return this;
    }

    /**
     * Time that the code of the plugin spends in DISABLE, LOAD or ENABLE.
     */
    public FakeEngine pluginCost(Step step, Duration duration) {
        pluginCosts.put(step, duration);
        return this;
    }

    /**
     * Answers of {@link #quiet}, one per tick. After the last one the plugin is quiet.
     */
    public FakeEngine quiet(String plugin, Boolean... perTick) {
        quiet.put(new PluginId(plugin), new ArrayList<>(Arrays.asList(perTick)));
        return this;
    }

    public FakeEngine neverQuiet(String plugin) {
        quiet.put(new PluginId(plugin), null);
        return this;
    }

    /**
     * Keeps the results of prepare for this plugin back until {@link #releasePrepare}.
     */
    public FakeEngine holdPrepare(String plugin) {
        held.add(new PluginId(plugin));
        return this;
    }

    public void releasePrepare(String plugin) {
        var id = new PluginId(plugin);
        held.remove(id);
        var results = waiting.remove(id);
        if (results != null) results.forEach(tasks::async);
    }

    public FakeEngine holdData() {
        holdData = true;
        return this;
    }

    public void releaseData() {
        holdData = false;
        if (dataWaiting != null) tasks.main(dataWaiting);
        dataWaiting = null;
    }

    /**
     * What an unload, a disable or a failed load of this plugin counts.
     */
    public FakeEngine cleans(String plugin, CleanCount... counts) {
        cleaned.put(new PluginId(plugin), List.of(counts));
        return this;
    }

    public FakeEngine finishReport(FinishReport report) {
        finishReport = report;
        return this;
    }

    public FakeEngine dataReport(CleanCount... counts) {
        dataReport = List.of(counts);
        return this;
    }

    /**
     * Keeps the class loaders that unloads of this plugin give away strongly reachable.
     */
    public FakeEngine leak(String plugin) {
        leaking.add(new PluginId(plugin));
        return this;
    }

    // ---- results ----

    public List<Prepared> prepared() {
        synchronized (prepared) {
            return List.copyOf(prepared);
        }
    }

    public int finishes() {
        return finishes;
    }

    List<String> leftovers() {
        var found = new ArrayList<String>();
        for (var jar : prepared()) {
            if (jar.loads + jar.discards != 1)
                found.add("prepared jar " + jar + " was loaded " + jar.loads + " and discarded " + jar.discards + " times");
        }
        if (phase == Phase.OPEN) found.add("the last operation never called finishOperation");
        if (phase == Phase.FINISHED) found.add("the last operation never called " + (hooked ? "Hooks.after" : "Hooks.before and Hooks.after"));
        if (dataRunning) found.add("a data reload is still running");
        begun.keySet().forEach(id -> found.add(id + " is still begun"));
        return found;
    }

    // ---- engine ----

    @Override
    public CompletableFuture<PreparedJar> prepare(Path jar, OpOptions o) {
        tasks.requireOffMain("engine.prepare");
        requireNoData("prepare");
        var future = new CompletableFuture<PreparedJar>();
        FakePlugin plugin;
        String hash;
        try {
            plugin = FakePlugin.read(jar);
            hash = Hashes.sha256(jar);
        } catch (IOException e) {
            log.add("prepare " + jar.getFileName());
            var id = new PluginId(jar.getFileName().toString());
            tasks.async(() -> future.completeExceptionally(
                new EngineException(Step.PREPARE, id, Left.INTACT, Optional.empty(), List.of(), "cannot read " + jar, e)));
            return future;
        }
        log.add("prepare " + plugin.name() + " " + plugin.version());
        Runnable answer = () -> {
            try {
                failIfScripted(Step.PREPARE, plugin.id(), plugin.version(), Optional.empty());
                if (plugin.tooNew())
                    throw new EngineException(Step.PREPARE, plugin.id(), Left.INTACT, Optional.empty(), List.of(),
                        "class version " + plugin.classVersion(), null);
                var result = new Prepared(jar, plugin, hash);
                synchronized (prepared) {
                    prepared.add(result);
                }
                future.complete(result);
            } catch (EngineException | RuntimeException e) {
                future.completeExceptionally(e);
            }
        };
        if (held.contains(plugin.id())) waiting.computeIfAbsent(plugin.id(), key -> new ArrayList<>()).add(answer);
        else tasks.async(answer);
        return future;
    }

    @Override
    public void warmBeforeMain() {
        tasks.requireOffMain("engine.warmBeforeMain");
        warmCalls++;
        if (warmFailure != null) throw warmFailure;
    }

    /** How often {@link #warmBeforeMain} was called; it is no entry of the call log. */
    public int warmCalls() {
        return warmCalls;
    }

    /** Makes {@link #warmBeforeMain} throw this, as an engine that breaks its own contract does. */
    public FakeEngine warmFails(RuntimeException failure) {
        warmFailure = failure;
        return this;
    }

    @Override
    public void discard(PreparedJar p) {
        tasks.requireMain("engine.discard");
        requireNoData("discard");
        var jar = own(p);
        log.add("discard " + jar.plugin.name() + " " + jar.plugin.version());
        jar.discards++;
        checkUsedOnce(jar);
    }

    @Override
    public UnloadTicket unload(PluginId id, StepRecorder rec) throws EngineException {
        tasks.requireMain("engine.unload");
        log.add("unload " + id);
        touch("unload " + id);
        requireNotBegun("unload", id);
        var entry = entry(id);
        var ticket = takeDown(entry, rec);
        platform.remove(entry);
        return ticket;
    }

    @Override
    public UnloadTicket disable(PluginId id, StepRecorder rec) throws EngineException {
        tasks.requireMain("engine.disable");
        log.add("disable " + id);
        touch("disable " + id);
        requireNotBegun("disable", id);
        var entry = entry(id);
        if (entry.state() != PluginState.ENABLED)
            throw new EngineException(Step.PLAN, id, Left.INTACT, Optional.empty(), List.of(), id + " is already disabled", null);
        var ticket = takeDown(entry, rec);
        entry.disable();
        return ticket;
    }

    @Override
    public boolean quiet(PluginId id) {
        tasks.requireMain("engine.quiet");
        log.add("quiet " + id);
        requireNothingBegun("engine.quiet");
        var last = quietAsked.put(id, tasks.tickNumber());
        if (last != null && last == tasks.tickNumber()) throw violations.fail("engine.quiet was asked twice in one tick for " + id);
        var answers = quiet.getOrDefault(id, List.of());
        var now = answers != null && (answers.isEmpty() || answers.removeFirst());
        if (now) notQuiet.remove(id);
        return now;
    }

    @Override
    public LoadedPlugin load(PreparedJar p, OpOptions o, StepRecorder rec) throws EngineException {
        tasks.requireMain("engine.load");
        var jar = own(p);
        var plugin = jar.plugin;
        var id = plugin.id();
        log.add("load " + plugin.name() + " " + plugin.version());
        touch("load " + id);
        requireNothingBegun("load " + id);
        requireLoadable(jar, false);
        var loader = new FakeLoader();
        upSteps(UP_STEPS, jar, loader, rec);
        platform.add(plugin, jar.jar, loader);
        return loaded(jar, o);
    }

    @Override
    public boolean staged() {
        return staged;
    }

    @Override
    public void begin(PreparedJar p, OpOptions o, StepRecorder rec) throws EngineException {
        tasks.requireMain("engine.begin");
        requireStaged("begin");
        var jar = own(p);
        var id = jar.plugin.id();
        log.add("begin " + jar.plugin.name() + " " + jar.plugin.version());
        touch("begin " + id);
        requireLoadable(jar, true);
        var loader = new FakeLoader();
        upSteps(EnumSet.of(Step.LOAD), jar, loader, rec);
        platform.add(jar.plugin, jar.jar, null);
        begun.put(id, new BegunPlugin(jar, o, loader, tasks.tickNumber()));
    }

    @Override
    public LoadedPlugin complete(PluginId id, StepRecorder rec) throws EngineException {
        tasks.requireMain("engine.complete");
        requireStaged("complete");
        log.add("complete " + id);
        touch("complete " + id);
        var one = takeBegun("complete", id);
        var entry = entry(id);
        try {
            requireDependencies(one.jar.plugin, false);
            upSteps(EnumSet.of(Step.ENABLE, Step.COMMANDS), one.jar, one.loader, rec);
        } catch (EngineException e) {
            platform.remove(entry);
            throw e;
        }
        platform.enable(entry, one.loader);
        return loaded(one.jar, one.options);
    }

    @Override
    public UnloadTicket withdraw(PluginId id, boolean keepListed, StepRecorder rec) throws EngineException {
        tasks.requireMain("engine.withdraw");
        requireStaged("withdraw");
        log.add("withdraw " + id + (keepListed ? " listed" : ""));
        touch("withdraw " + id);
        var one = takeBegun("withdraw", id);
        var entry = entry(id);
        notQuiet.put(id, tasks.tickNumber());
        var ticket = new UnloadTicket(id, one.jar.plugin.version(), one.jar.jar, List.of(new WeakReference<>(one.loader)),
            cleaned.getOrDefault(id, List.of()), List.of());
        try {
            for (var step : EnumSet.of(Step.CLEAN, Step.VERIFY_CLEAN))
                runStep(step, id, one.jar.plugin.version(), false, rec, Optional.of(ticket));
        } catch (EngineException e) {
            if (e.left() == Left.REMOVED) platform.remove(entry);
            throw e;
        }
        if (!keepListed) platform.remove(entry);
        return ticket;
    }

    /**
     * What every load checks before the plugin's own code runs; the jar is used up.
     */
    private void requireLoadable(Prepared jar, boolean begunCounts) throws EngineException {
        var plugin = jar.plugin;
        var id = plugin.id();
        jar.loads++;
        checkUsedOnce(jar);
        notQuiet.forEach((other, since) -> {
            if (!mayLoadUnquiet && tasks.tickNumber() - since < QUIET_TICKS) throw violations.fail("load " + id + " although " + other + " is not known to be quiet");
        });
        checkSameBytes(jar);
        for (var other : platform.entries()) {
            var taken = other.plugin().answersTo(id) || plugin.provides().stream().anyMatch(name -> other.plugin().answersTo(new PluginId(name)));
            if (taken) throw loadFailure(id, plugin.name() + " is taken by " + other.plugin().name());
        }
        requireDependencies(plugin, begunCounts);
    }

    private void requireDependencies(FakePlugin plugin, boolean begunCounts) throws EngineException {
        for (var needed : plugin.ids(plugin.required())) {
            var there = platform.entries().stream().anyMatch(e -> e.plugin().answersTo(needed)
                && (e.state() == PluginState.ENABLED || begunCounts && begun.containsKey(e.plugin().id())));
            if (!there) throw loadFailure(plugin.id(), plugin.name() + " needs " + needed);
        }
    }

    private void upSteps(Set<Step> steps, Prepared jar, FakeLoader loader, StepRecorder rec) throws EngineException {
        var plugin = jar.plugin;
        var id = plugin.id();
        var ticket = new UnloadTicket(id, plugin.version(), jar.jar, List.of(new WeakReference<>(loader)), List.of(), List.of());
        for (var step : steps) {
            try {
                runStep(step, id, plugin.version(), step != Step.COMMANDS, rec, Optional.of(ticket));
            } catch (EngineException e) {
                cleaned.getOrDefault(id, List.of()).forEach(count -> rec.clean(count.what(), count.count()));
                throw e;
            }
        }
    }

    private LoadedPlugin loaded(Prepared jar, OpOptions o) {
        somethingLoaded = true;
        var notApplied = jar.plugin.findings().stream()
            .filter(finding -> finding.support() == Support.NEEDS_DATA && !o.data()).toList();
        return new LoadedPlugin(jar.plugin.id(), jar.jar, notApplied, List.of());
    }

    @Override
    public FinishReport finishOperation(StepRecorder rec) {
        tasks.requireMain("engine.finishOperation");
        log.add("finish");
        requireNothingBegun("finishOperation");
        if (phase == Phase.FINISHED) throw violations.fail("finishOperation was called twice in one operation");
        if (phase == Phase.IDLE) throw violations.fail("finishOperation was called outside an operation");
        if (!finishMayInterruptData) requireNoData("finishOperation");
        phase = Phase.FINISHED;
        finishes++;
        try {
            runStep(Step.FINISH, PluginId.OPERATION, "", false, rec, Optional.empty());
        } catch (EngineException e) {
            throw new IllegalStateException(e);
        }
        return finishReport;
    }

    @Override
    public CompletableFuture<List<CleanCount>> dataReload(StepRecorder rec) {
        tasks.requireMain("engine.dataReload");
        log.add("data");
        if (platform.kind() == PluginKind.VELOCITY) throw violations.fail("dataReload was called on Velocity");
        touch("dataReload");
        requireNothingBegun("dataReload");
        if (dataDone) throw violations.fail("dataReload was called twice in one operation");
        if (!somethingLoaded) throw violations.fail("dataReload was called in an operation that loaded nothing");
        var future = new CompletableFuture<List<CleanCount>>();
        dataDone = true;
        dataRunning = true;
        Runnable answer = () -> {
            dataRunning = false;
            try {
                runStep(Step.DATA, PluginId.OPERATION, "", false, rec, Optional.empty());
                future.complete(dataReport);
            } catch (EngineException | RuntimeException e) {
                future.completeExceptionally(e);
            }
        };
        if (holdData) dataWaiting = answer;
        else tasks.main(answer);
        return future;
    }

    // ---- hooks ----

    void beforeHook() {
        requireNoData("Hooks.before");
        if (phase != Phase.IDLE) throw violations.fail("Hooks.before inside an operation");
        phase = Phase.OPEN;
        hooked = true;
    }

    void askHook(PluginId id) {
        if (phase != Phase.IDLE) throw violations.fail("Hooks.askUnload " + id + " inside an operation");
        requireEnabled("Hooks.askUnload", id);
    }

    void stateHook(PluginId id) {
        if (phase != Phase.OPEN || !hooked) throw violations.fail("Hooks.collectState " + id + " not between Hooks.before and finishOperation");
        requireEnabled("Hooks.collectState", id);
    }

    void afterHook() {
        if (phase == Phase.OPEN) throw violations.fail("Hooks.after before finishOperation");
        if (phase == Phase.IDLE) throw violations.fail("Hooks.after outside an operation");
        if (!hooked) throw violations.fail("Hooks.after without Hooks.before");
        close();
    }

    void endOperation() {
        if (phase != Phase.FINISHED) throw violations.fail("endOperation without finishOperation");
        if (hooked) throw violations.fail("endOperation in an operation with hooks");
        close();
    }

    // ---- inside ----

    private static final class FakeLoader extends ClassLoader {
    }

    private void close() {
        phase = Phase.IDLE;
        hooked = false;
        dataDone = false;
        somethingLoaded = false;
        notQuiet.clear();
    }

    private void requireEnabled(String call, PluginId id) {
        var enabled = platform.entry(id).filter(entry -> entry.state() == PluginState.ENABLED).isPresent();
        if (!enabled) throw violations.fail(call + " for " + id + ", which is down");
    }

    private void requireStaged(String call) {
        if (!staged) throw violations.fail("engine." + call + " although the engine is not staged");
    }

    private void requireNothingBegun(String call) {
        if (!begun.isEmpty()) throw violations.fail(call + " although these are begun: " + begun.keySet());
    }

    private void requireNotBegun(String call, PluginId id) {
        if (begun.containsKey(id)) throw violations.fail(call + " " + id + ", which is only begun");
    }

    private BegunPlugin takeBegun(String call, PluginId id) {
        var one = begun.remove(id);
        if (one == null) throw violations.fail(call + " " + id + ", which is not begun");
        if (one.tick != tasks.tickNumber()) throw violations.fail(call + " " + id + ", which was begun in an earlier tick");
        return one;
    }

    private void requireNoData(String call) {
        if (dataRunning) throw violations.fail(call + " was called before the data reload was done");
    }

    private void checkSameBytes(Prepared jar) {
        String hash;
        try {
            hash = Hashes.sha256(jar.jar);
        } catch (IOException e) {
            throw violations.fail("the prepared jar is gone: " + jar);
        }
        if (!hash.equals(jar.hash)) throw violations.fail("the prepared jar has changed: " + jar);
    }

    private FailureScript addFailure(FailureScript script) {
        failures.add(script);
        return script;
    }

    private void touch(String call) {
        requireNoData(call);
        if (phase == Phase.FINISHED) throw violations.fail(call + " between finishOperation and Hooks.after");
        phase = Phase.OPEN;
    }

    private Prepared own(PreparedJar p) {
        if (p instanceof Prepared jar && prepared().contains(jar)) return jar;
        throw violations.fail("not a jar that this engine prepared: " + p);
    }

    private void checkUsedOnce(Prepared jar) {
        if (jar.loads + jar.discards > 1)
            throw violations.fail("prepared jar " + jar + " was loaded " + jar.loads + " and discarded " + jar.discards + " times");
    }

    private FakePlatform.Entry entry(PluginId id) throws EngineException {
        var entry = platform.entry(id);
        if (entry.isEmpty())
            throw new EngineException(Step.PLAN, id, Left.INTACT, Optional.empty(), List.of(), id + " is not listed", null);
        return entry.get();
    }

    private UnloadTicket takeDown(FakePlatform.Entry entry, StepRecorder rec) throws EngineException {
        var plugin = entry.plugin();
        var enabled = entry.state() == PluginState.ENABLED;
        var loaders = new ArrayList<WeakReference<ClassLoader>>();
        if (enabled) loaders.add(new WeakReference<>(entry.loader()));
        var counts = enabled ? cleaned.getOrDefault(plugin.id(), List.of()) : List.<CleanCount>of();
        var ticket = new UnloadTicket(plugin.id(), plugin.version(), entry.jar(), loaders, counts, List.of());
        try {
            for (var step : DOWN_STEPS) {
                if (step == Step.DISABLE && !enabled) continue;
                runStep(step, plugin.id(), plugin.version(), step == Step.DISABLE, rec, Optional.of(ticket));
            }
        } catch (EngineException e) {
            if (e.left() != Left.INTACT) letGo(entry, enabled);
            if (e.left() == Left.DISABLED_LISTED) entry.disable();
            if (e.left() == Left.REMOVED) platform.remove(entry);
            throw e;
        }
        letGo(entry, enabled);
        return ticket;
    }

    private void letGo(FakePlatform.Entry entry, boolean wasEnabled) {
        if (wasEnabled) notQuiet.put(entry.plugin().id(), tasks.tickNumber());
        if (entry.loader() != null && leaking.contains(entry.plugin().id())) leaked.add(entry.loader());
    }

    private void runStep(Step step, PluginId id, String version, boolean pluginCode, StepRecorder rec,
                         Optional<UnloadTicket> ticket) throws EngineException {
        if (rec == null) throw violations.fail("no StepRecorder for " + step + " " + id);
        try (var scope = rec.enter(step, id)) {
            clock.advance(costs.getOrDefault(step, Duration.ZERO));
            if (pluginCode) {
                try (var code = rec.pluginCode(step, id)) {
                    clock.advance(pluginCosts.getOrDefault(step, Duration.ZERO));
                    var own = during.remove(step + " " + id);
                    if (own != null) own.run();
                }
            }
            failIfScripted(step, id, version, ticket);
        }
    }

    private void failIfScripted(Step step, PluginId id, String version, Optional<UnloadTicket> ticket) throws EngineException {
        for (var script : failures) {
            if (script.step != step || !script.id.equals(id) || script.times == 0) continue;
            if (script.version != null && !script.version.equals(version)) continue;
            script.times--;
            if (script.unchecked != null) throw script.unchecked;
            var lost = script.left == Left.INTACT ? Optional.<UnloadTicket>empty() : ticket;
            throw new EngineException(step, id, script.left, lost, script.residues, "scripted failure of " + step + " " + id,
                new IllegalStateException("scripted"));
        }
    }

    private static EngineException loadFailure(PluginId id, String message) {
        return new EngineException(Step.LOAD, id, Left.REMOVED, Optional.empty(), List.of(), message, null);
    }
}
