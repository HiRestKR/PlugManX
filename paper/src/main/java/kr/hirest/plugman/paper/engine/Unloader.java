package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.paper.clean.CleanReport;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.clean.Cleaner;
import org.bukkit.plugin.Plugin;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Takes one target down: the steps while it is enabled, the disable, the steps after it, and a last look at what is left.
 * Every step is guarded; nothing of the plugin's code can stop the sequence. The target is given to the operation before
 * the first step, so that finish sees it whatever happens. Main thread, inside one task.
 */
final class Unloader {
    /**
     * @param loaders  the closed loaders, weakly
     * @param residues finished lines: what stays, and the steps that failed
     * @param listed   the plugin list still holds the instance
     */
    record Down(CleanReport report, List<WeakReference<ClassLoader>> loaders, List<String> residues, boolean listed) {
    }

    private final EngineServer server;
    private final CleanSteps steps;
    private final EnableMark mark;
    private final Function<Reason, String> text;
    private final EngineProblem.Texts texts;
    private final StepTrace trace;

    Unloader(EngineServer server, CleanSteps steps, EnableMark mark, Function<Reason, String> text, EngineProblem.Texts texts,
             StepTrace trace) {
        this.server = Objects.requireNonNull(server, "server");
        this.steps = Objects.requireNonNull(steps, "steps");
        this.mark = Objects.requireNonNull(mark, "mark");
        this.text = Objects.requireNonNull(text, "text");
        this.texts = Objects.requireNonNull(texts, "texts");
        this.trace = Objects.requireNonNull(trace, "trace");
    }

    /**
     * @param failed the progress of a failed load, otherwise null
     */
    Down take(PluginId id, TargetRef target, CleanSteps.Mode mode, LoadProgress failed, StepRecorder rec, OperationState state) {
        CleanSteps.Work work;
        try (var time = trace.enter(Step.CLEAN, "begin", id)) {
            work = steps.begin(id, target, mode, failed);
        }
        state.down(id, target, work);
        var lines = new ArrayList<String>();
        var report = clean(id, target, work.before(), rec);
        var plugin = target.plugin();
        if (plugin != null && plugin.isEnabled()) disable(id, plugin, rec, lines);
        report = report.plus(clean(id, target, work.after(), rec));
        state.cleaned(report.counts());
        List<Reason> left;
        try (var scope = rec.enter(Step.VERIFY_CLEAN, id); var time = trace.enter(Step.VERIFY_CLEAN, "", id)) {
            left = steps.left(target, mode);
        } catch (RuntimeException | LinkageError e) {
            left = List.of(failed("verify", PlainCause.text(e)));
        }
        for (var reason : left) lines.add(text.apply(reason));
        lines.addAll(report.residues());
        for (var failure : report.failures()) lines.add(text.apply(failed(failure.step(), failure.message())));
        return new Down(report, work.closed(), lines.stream().distinct().toList(), plugin != null && server.listed(plugin));
    }

    private CleanReport clean(PluginId id, TargetRef target, List<CleanStep> list, StepRecorder rec) {
        try (var scope = rec.enter(Step.CLEAN, id)) {
            return new Cleaner(list, text, name -> trace.enter(Step.CLEAN, name, id)).run(target);
        }
    }

    /**
     * The plugin part of the time begins when every other listener of the disable event has run and ends with the server's
     * call, because nothing is called in between: what the server does after {@code onDisable} (flushing the log, closing
     * the loader, cancelling tasks) is in it, and the texts say so.
     */
    private void disable(PluginId id, Plugin plugin, StepRecorder rec, List<String> lines) {
        try (var scope = rec.enter(Step.DISABLE, id); var time = trace.enter(Step.DISABLE, "", id)) {
            var code = new Scope[1];
            try (var watch = mark.onDisabling(plugin, () -> code[0] = rec.pluginCode(Step.DISABLE, id))) {
                server.disable(plugin);
            } catch (Throwable thrown) {
                lines.add(text.apply(failed("disable", PlainCause.text(thrown))));
            } finally {
                if (code[0] != null) code[0].close();
            }
            if (!plugin.isEnabled()) return;
            lines.add(text.apply(failed("disable", texts.apply(EngineProblem.STILL_ENABLED, List.of()))));
            try (var direct = rec.pluginCode(Step.DISABLE, id)) {
                server.disableDirectly(plugin);
            } catch (Throwable thrown) {
                lines.add(text.apply(failed("disable", PlainCause.text(thrown))));
            }
        }
    }

    private static Reason failed(String step, String cause) {
        return Reason.of(MessageKey.RESIDUE_STEP_FAILED, step, cause);
    }
}
