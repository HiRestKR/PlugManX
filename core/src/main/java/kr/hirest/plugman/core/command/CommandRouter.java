package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The root command of every platform. Any thread; nothing blocks, and what needs the main thread hops there. Nothing is
 * thrown at the caller: a command that breaks is answered with error.internal.
 */
public final class CommandRouter {
    private static final Logger LOG = LoggerFactory.getLogger(CommandRouter.class);
    private static final String ADMIN = "plugman.admin";

    private final CommandEnv env;
    private final Completion completion;
    private final Map<Sub, Consumer<Call>> handlers = new EnumMap<>(Sub.class);
    private volatile boolean stopped;

    public CommandRouter(CommandEnv env) {
        this.env = env;
        completion = new Completion(env.profile(), new CompletionCache(env.platform(), env.files(), env.clock()));
        new QueryCommands(env).register(handlers);
        new ReportCommands(env).register(handlers);
        var planning = new Planning(env);
        new OperationCommands(env, planning).register(handlers);
        new DryRunCommand(env, planning).register(handlers);
        new CheckCommand(env).register(handlers);
        new AdminCommands(env).register(handlers);
    }

    /**
     * @param label what was typed; texts always show the root command of the platform
     */
    public void execute(Actor actor, String label, String[] args) {
        var reply = new Reply(actor, env.messages(), env.console());
        try {
            execute(actor, reply, List.of(args));
        } catch (Throwable t) {
            reply.failed(t);
        }
    }

    /**
     * Completions for the last word. From a snapshot that is at most about a second old; the first call may know the
     * subcommands only.
     */
    public List<String> suggest(Actor actor, String[] args) {
        if (stopped) return List.of();
        try {
            return completion.suggest(permission -> may(actor, permission), List.of(args));
        } catch (Throwable t) {
            LOG.warn("Cannot complete a command", t);
            return List.of();
        }
    }

    /**
     * Whether the root command is shown to this actor at all.
     */
    public static boolean canUse(Actor actor) {
        return may(actor, Sub.HELP.permission());
    }

    /**
     * From now on every command is answered with error.stopping.
     */
    public void stop() {
        stopped = true;
    }

    private void execute(Actor actor, Reply reply, List<String> args) {
        if (stopped) {
            reply.line(MessageKey.ERROR_STOPPING);
            return;
        }
        var words = args.stream().filter(word -> !word.isBlank()).toList();
        var found = words.isEmpty() ? Sub.of(Sub.HELP.word()) : Sub.of(words.getFirst());
        if (found.isEmpty()) {
            reply.line(MessageKey.ERROR_UNKNOWN_COMMAND, words.getFirst());
            return;
        }
        var sub = found.get();
        if (!may(actor, sub.permission())) {
            reply.line(MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        var parsed = Args.parse(sub, words.isEmpty() ? List.of() : words.subList(1, words.size()));
        if (!valid(sub, parsed, reply)) return;
        if (parsed.all() && sub.allPermission().filter(permission -> !may(actor, permission)).isPresent()) {
            reply.line(MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        handlers.get(sub).accept(new Call(sub, parsed, reply, permitted(actor, sub), actor.player()));
    }

    private static Set<Sub> permitted(Actor actor, Sub sub) {
        if (sub != Sub.HELP) return Set.of();
        return Arrays.stream(Sub.values()).filter(other -> may(actor, other.permission())).collect(Collectors.toUnmodifiableSet());
    }

    private boolean valid(Sub sub, Args args, Reply reply) {
        if (args.unknownFlag().isPresent()) {
            reply.line(MessageKey.ERROR_UNKNOWN_FLAG, args.unknownFlag().get());
        } else if (sub.words() == Sub.Words.NONE && !args.words().isEmpty()) {
            reply.line(MessageKey.ERROR_UNKNOWN_COMMAND, args.text());
        } else if (sub.words() == Sub.Words.COMMAND && args.words().isEmpty()) {
            reply.line(MessageKey.ERROR_SPECIFY_COMMAND);
        } else if (sub.words() == Sub.Words.COMMAND && args.words().size() > 1) {
            reply.line(MessageKey.ERROR_UNKNOWN_COMMAND, String.join(" ", args.words().subList(1, args.words().size())));
        } else if (needsName(sub) && args.words().isEmpty()) {
            reply.line(MessageKey.ERROR_SPECIFY_PLUGIN);
        } else {
            return true;
        }
        reply.line(env.usage(sub));
        return false;
    }

    private static boolean needsName(Sub sub) {
        return !Arrays.asList(Sub.Words.NONE, Sub.Words.COMMAND, Sub.Words.OPTIONAL).contains(sub.words());
    }

    /**
     * Whether the actor is the console or has the permission, itself or through plugman.admin.
     */
    public static boolean may(Actor actor, String permission) {
        return actor.isConsole() || actor.has(permission) || actor.has(ADMIN);
    }
}
