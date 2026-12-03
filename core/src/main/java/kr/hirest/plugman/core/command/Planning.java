package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.wire.Launcher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Turns the words of a command into a plan, the same way for an operation and for a dry run. The plan is made fresh every
 * time and changes nothing. Any thread.
 */
final class Planning {
    /**
     * @param versions  the versions that run now
     * @param near      names like the one typed, when there is no such plugin
     * @param confirmed whether the last word was the confirmation
     * @param rejected  the words themselves are wrong, nothing was planned; the plan says why
     */
    record Draft(Plan plan, Map<PluginId, String> versions, List<String> near, boolean confirmed, boolean rejected) {
    }

    private final CommandEnv env;

    Planning(CommandEnv env) {
        this.env = env;
    }

    /**
     * @param words what follows the operation
     * @param all   whether {@code all} means every plugin
     */
    CompletableFuture<Draft> draft(Op op, Args args, List<String> words, boolean all) {
        var name = String.join(" ", words);
        if (args.has(Args.DATA) && !env.profile().data())
            return rejected(op, args, name, Reason.of(MessageKey.REFUSED_DATA_UNSUPPORTED), List.of());
        if (op == Op.LOAD && (name.contains("/") || name.contains("\\") || name.contains("..")))
            return rejected(op, args, name, Reason.of(MessageKey.LOAD_BAD_NAME, name), List.of());
        var out = new CompletableFuture<Draft>();
        try {
            env.platform().tasks().main(() -> {
                try {
                    onMain(op, args, words, all).whenComplete((draft, error) -> {
                        if (error == null) out.complete(draft);
                        else out.completeExceptionally(error);
                    });
                } catch (Throwable t) {
                    out.completeExceptionally(t);
                }
            });
        } catch (Throwable t) {
            out.completeExceptionally(t);
        }
        return out;
    }

    private CompletableFuture<Draft> onMain(Op op, Args args, List<String> words, boolean all) {
        var plugins = List.copyOf(env.platform().plugins());
        var versions = new LinkedHashMap<PluginId, String>();
        plugins.forEach(info -> versions.put(info.id(), info.version()));
        var typed = String.join(" ", words);
        var full = typed + " " + Args.CONFIRM;
        // a name that ends in the word is a name first
        var isName = args.confirm() && (op == Op.LOAD ? env.files().loadableNames().stream().anyMatch(full::equalsIgnoreCase)
            : Names.find(plugins, full).isPresent());
        var name = isName ? full : typed;
        var confirmed = args.confirm() && !isName;
        CompletableFuture<Plan> plan;
        if (op == Op.LOAD) {
            plan = env.launcher().planLoad(name, options(args));
        } else if (all && !isName && Args.isAll(words)) {
            plan = env.launcher().plan(op, List.of(), true, options(args));
        } else {
            var found = Names.find(plugins, name);
            if (found.isEmpty()) return rejected(op, args, name, Reason.of(MessageKey.ERROR_INVALID_PLUGIN, name),
                Names.closest(plugins.stream().map(info -> info.id().name()).toList(), name));
            plan = env.launcher().plan(op, List.of(found.get().id()), false, options(args));
        }
        return plan.thenApply(made -> new Draft(made, versions, List.of(), confirmed, false));
    }

    private CompletableFuture<Draft> rejected(Op op, Args args, String name, Reason reason, List<String> near) {
        return CompletableFuture.completedFuture(new Draft(refusal(op, args, name, false, reason), Map.of(), near, false, true));
    }

    /**
     * A refused plan under the name that was typed.
     */
    Plan refusal(Op op, Args args, String name, boolean all, Reason reason) {
        return Launcher.refused(op, List.of(new PluginId(name)), all, options(args), reason);
    }

    private OpOptions options(Args args) {
        return new OpOptions(args.has(Args.DATA), args.has(Args.FORCE), env.config().values().dependentsMode());
    }

    /**
     * The refusal, with the closest names.
     */
    static void answer(Reply reply, Draft draft) {
        draft.plan().refusal().ifPresent(reply::line);
        if (!draft.near().isEmpty()) reply.line(MessageKey.ERROR_DID_YOU_MEAN, String.join(", ", draft.near()));
    }
}
