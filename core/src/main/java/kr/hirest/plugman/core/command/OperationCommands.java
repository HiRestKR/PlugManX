package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.plan.PlanText;
import kr.hirest.plugman.core.wire.Launcher;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * load, unload, reload, restart, enable and disable: a place in the line, then plan, confirm, result. The start and the
 * result go to the actor and to the console, so an operation whose sender left is still told about.
 */
final class OperationCommands {
    private static final Logger LOG = LoggerFactory.getLogger(OperationCommands.class);

    private final CommandEnv env;
    private final Planning planning;
    private final ResultLines lines;

    OperationCommands(CommandEnv env, Planning planning) {
        this.env = env;
        this.planning = planning;
        lines = new ResultLines(env.messages(), env::shown);
    }

    void register(Map<Sub, Consumer<Call>> handlers) {
        for (var sub : Sub.values()) if (sub.op().isPresent()) handlers.put(sub, this::run);
    }

    private void run(Call call) {
        var asked = new Asked(call);
        var launch = env.launcher().submit(asked);
        if (launch.ahead() > 0 && !launch.result().isDone())
            call.reply().both(env.messages().line(MessageKey.OP_QUEUED, subject(asked.op, asked.all ? "all" : call.args().text()), launch.ahead()));
        var printed = new CompletableFuture<Void>();
        launch.result().whenComplete((result, error) -> {
            if (error != null && !(error instanceof CancellationException)) call.reply().failed(error);
            else if (error == null && asked.running != null) finished(call.reply(), asked, result, printed);
        });
        env.then(call.reply(), printed.thenCombine(launch.report(), (done, ref) -> ref), ref ->
            ref.ifPresent(report -> call.reply().both(env.messages().line(MessageKey.OP_REPORT, env.shown(report.text())))));
    }

    /**
     * One command in the line.
     */
    private final class Asked implements Launcher.Request {
        private final Call call;
        private final Op op;
        private final boolean all;
        private volatile Planning.Draft draft;
        private volatile Plan running;
        private volatile long started;

        Asked(Call call) {
            this.call = call;
            op = call.sub().op().orElseThrow();
            all = call.args().all() && call.sub().allPermission().isPresent();
        }

        @Override
        public CompletableFuture<Plan> plan() {
            var blocked = env.config().snapshot().blocked();
            if (blocked.isPresent()) return CompletableFuture.completedFuture(refused(blocked.get()));
            return planning.draft(op, call.args(), call.args().words(), call.sub().allPermission().isPresent()).thenApply(made -> {
                draft = made;
                var plan = made.plan();
                // a load that found no file has no target of its own
                return plan.refusal().isPresent() && plan.targets().isEmpty() && !plan.all() ? refused(plan.refusal().get()) : plan;
            });
        }

        @Override
        public Plan refused(Reason reason) {
            return planning.refusal(op, call.args(), call.args().text(), all, reason);
        }

        @Override
        public boolean planned(Plan plan) {
            var reply = call.reply();
            var members = PlanText.members(plan).size();
            if (plan.refusal().isPresent()) {
                var made = draft;
                if (made != null && made.plan().refusal().equals(plan.refusal())) Planning.answer(reply, made);
                else reply.line(plan.refusal().get());
                return false;
            }
            if (members == 0) {
                reply.line(MessageKey.DRYRUN_NOTHING);
                plan.skipped().forEach(skip -> reply.line(MessageKey.OP_SKIPPED, skip.id().name(), skip.reason()));
                env.resultLine().accept("PLUGMAN-RESULT op=" + op.name().toLowerCase(Locale.ROOT) + " plugin=all ok=true rolledBack=false ms=0");
                return false;
            }
            if (env.launcher().needsConfirm(plan) && !draft.confirmed()) {
                reply.line(MessageKey.OP_CONFIRM, members,
                    "/" + env.profile().label() + " " + call.sub().word() + " " + call.args().typed() + " " + Args.CONFIRM);
                return false;
            }
            started = env.nanos().getAsLong();
            running = plan;
            reply.both(env.messages().line(MessageKey.OP_RUNNING, subject(op, plan.all() ? "all" : Names.join(plan.targets()))));
            return true;
        }
    }

    /**
     * The new version is read on the main thread. A result that comes there is printed at once, and so is one that comes
     * while PlugManX ends, when no task runs any more.
     */
    private void finished(Reply reply, Asked asked, Result result, CompletableFuture<Void> printed) {
        var tasks = env.platform().tasks();
        Runnable print = () -> {
            try {
                var tenths = (env.nanos().getAsLong() - asked.started) / 100_000_000L;
                lines.of(asked.running, result, versions(asked.running), tenths / 10 + "." + tenths % 10)
                    .forEach(line -> reply.both(Reply.prefixed(env.messages(), line)));
            } catch (Throwable t) {
                reply.failed(t);
            } finally {
                printed.complete(null);
            }
        };
        if (!showsVersion(asked.running) || tasks.onMain() || env.closed().getAsBoolean() || !result.outcomes().containsValue(Outcome.DONE)) {
            print.run();
            return;
        }
        try {
            tasks.main(print);
        } catch (Throwable t) {
            LOG.debug("The server takes no task any more", t);
            print.run();
        }
    }

    private static boolean showsVersion(Plan plan) {
        return !plan.all() && EnumSet.of(Op.LOAD, Op.RELOAD, Op.RESTART).contains(plan.op());
    }

    private Map<PluginId, String> versions(Plan plan) {
        var versions = new LinkedHashMap<PluginId, String>();
        if (!showsVersion(plan) || !env.platform().tasks().onMain()) return versions;
        try {
            for (var id : plan.targets()) env.platform().plugin(id).ifPresent(info -> versions.put(id, info.version()));
        } catch (Throwable t) {
            LOG.warn("Cannot read the version of {}", plan.targets(), t);
        }
        return versions;
    }

    /**
     * The operation and what it is about.
     */
    private Component subject(Op op, String about) {
        return Component.textOfChildren(env.messages().name(op), Component.text(" " + about));
    }
}
