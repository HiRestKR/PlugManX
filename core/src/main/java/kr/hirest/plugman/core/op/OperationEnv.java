package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.FingerprintNow;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.store.JarStore;

import java.nio.file.Path;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Everything {@link Operations} is wired to.
 *
 * @param fingerprintNow measures a plan again: the plan and where the chosen jars lie now; must run on the main thread
 * @param split          the bundles of an {@code all} plan (connected members), each a plan of its own, in run order
 * @param resultLine     gets the {@code PLUGMAN-RESULT} line of every operation
 * @param console        gets lines such as {@code hook.failed}
 * @param nanos          the clock that times the steps; {@code System::nanoTime}
 */
public record OperationEnv(Platform platform, JarStore store, Messages messages, StateSession state, LeakSink leaks,
                           ReportSink reports, FingerprintNow fingerprintNow,
                           Function<Plan, List<Plan>> split,
                           Consumer<String> resultLine, Consumer<Reason> console, InstantSource clock, LongSupplier nanos) {
    public OperationEnv {
        Objects.requireNonNull(platform, "platform");
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(messages, "messages");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(leaks, "leaks");
        Objects.requireNonNull(reports, "reports");
        Objects.requireNonNull(fingerprintNow, "fingerprintNow");
        Objects.requireNonNull(split, "split");
        Objects.requireNonNull(resultLine, "resultLine");
        var sink = Objects.requireNonNull(console, "console");
        console = reason -> {
            try {
                sink.accept(reason);
            } catch (Throwable broken) {
                // a console that fails must never lose a result or hold the queue
            }
        };
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(nanos, "nanos");
    }
}
