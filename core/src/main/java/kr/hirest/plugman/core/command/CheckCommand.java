package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.update.UpdateCheck;
import kr.hirest.plugman.core.update.UpdateResult;
import kr.hirest.plugman.core.util.Files2;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * check: looks for newer versions of one or all plugins, one check at a time. With {@code -f} the result lines go to
 * {@code updates.txt} in the data folder instead of the actor.
 */
final class CheckCommand {
    private static final Logger LOG = LoggerFactory.getLogger(CheckCommand.class);
    private static final String FILE = "updates.txt";

    private final CommandEnv env;

    CheckCommand(CommandEnv env) {
        this.env = env;
    }

    void register(Map<Sub, Consumer<Call>> handlers) {
        handlers.put(Sub.CHECK, this::check);
    }

    private void check(Call call) {
        env.main(call.reply(), () -> {
            var plugins = List.copyOf(env.platform().plugins());
            if (call.args().all()) run(call, plugins);
            else Names.require(call.reply(), plugins, call.args().text()).ifPresent(info -> run(call, List.of(info)));
        });
    }

    private void run(Call call, List<PluginInfo> plugins) {
        var reply = call.reply();
        if (env.updates().running()) {
            reply.line(MessageKey.CHECK_RUNNING);
            return;
        }
        reply.line(MessageKey.CHECK_HEADER);
        env.updates().check(plugins, reply::line).whenComplete((results, error) -> {
            // another check may have started in between, or everything ends
            if (error instanceof UpdateCheck.Unavailable refused)
                reply.line(refused.why() == UpdateCheck.Unavailable.Why.BUSY ? MessageKey.CHECK_RUNNING : MessageKey.ERROR_STOPPING);
            else if (error != null) reply.failed(error);
            else env.async(reply, () -> done(call, results));
        });
    }

    private void done(Call call, List<UpdateResult> results) {
        var reply = call.reply();
        var lines = new ArrayList<Component>();
        results.forEach(result -> lines.add(env.messages().get(result.reason())));
        var newer = count(results, UpdateResult.State.OUTDATED);
        var current = count(results, UpdateResult.State.UP_TO_DATE);
        var excluded = count(results, UpdateResult.State.EXCLUDED);
        var summary = call.args().all() ? Optional.of(env.messages().get(MessageKey.CHECK_DONE, newer, current,
            results.size() - newer - current - excluded)) : Optional.<Component>empty();
        if (!call.args().has(Args.FILE)) {
            reply.body(lines);
            summary.ifPresent(line -> reply.send(Reply.prefixed(env.messages(), line)));
            return;
        }
        summary.ifPresent(line -> reply.send(Reply.prefixed(env.messages(), line)));
        summary.ifPresent(lines::add);
        var file = env.platform().dataDirectory().resolve(FILE);
        try {
            var plain = PlainTextComponentSerializer.plainText();
            Files2.writeUnique(file, lines.stream().map(plain::serialize).collect(Collectors.joining("\n", "", "\n")));
            reply.line(MessageKey.CHECK_FILE_DONE, env.shown(file));
        } catch (IOException e) {
            LOG.warn("Cannot write {}", FILE, e);
            reply.line(MessageKey.CHECK_FILE_FAILED, Reply.text(e));
        }
    }

    private static int count(List<UpdateResult> results, UpdateResult.State state) {
        return (int) results.stream().filter(result -> result.state() == state).count();
    }
}
