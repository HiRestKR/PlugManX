package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * dump, reloadconfig, reloadmode and gui. File work runs on async tasks.
 */
final class AdminCommands {
    private static final Logger LOG = LoggerFactory.getLogger(AdminCommands.class);

    private final CommandEnv env;

    AdminCommands(CommandEnv env) {
        this.env = env;
    }

    void register(Map<Sub, Consumer<Call>> handlers) {
        handlers.put(Sub.DUMP, this::dump);
        handlers.put(Sub.RELOADCONFIG, this::reloadConfig);
        handlers.put(Sub.RELOADMODE, this::reloadMode);
        handlers.put(Sub.GUI, this::gui);
    }

    private void dump(Call call) {
        env.main(call.reply(), () -> env.dump().write(List.copyOf(env.platform().plugins())).whenComplete((file, error) -> {
            if (error == null) {
                call.reply().line(MessageKey.DUMP_DUMPED, env.shown(file));
                return;
            }
            LOG.warn("Cannot write the plugin list", error);
            call.reply().line(MessageKey.DUMP_ERROR);
        }));
    }

    /**
     * Either file that cannot be read keeps its last good state; the other one counts all the same.
     */
    private void reloadConfig(Call call) {
        env.async(call.reply(), () -> {
            var config = env.config().reload();
            var messages = env.messages().reload();
            config.ifPresent(problem -> call.reply().line(MessageKey.RELOADCONFIG_FAILED, problem));
            messages.ifPresent(call.reply()::line);
            if (config.isEmpty() && messages.isEmpty()) call.reply().line(MessageKey.RELOADCONFIG_RELOADED);
        });
    }

    private void reloadMode(Call call) {
        if (call.args().words().isEmpty()) {
            call.reply().line(MessageKey.RELOADMODE_CURRENT, name(env.config().values().dependentsMode()));
            return;
        }
        var mode = mode(call.args().text());
        if (mode.isEmpty()) {
            call.reply().line(MessageKey.RELOADMODE_INVALID, call.args().text());
            return;
        }
        env.async(call.reply(), () -> {
            if (env.config().setMode(mode.get())) call.reply().line(MessageKey.RELOADMODE_CHANGED, name(mode.get()));
            else call.reply().line(env.config().snapshot().blocked().orElse(Reason.of(MessageKey.RELOADMODE_SAVE_FAILED)));
        });
    }

    private static Optional<DependentsMode> mode(String word) {
        return Arrays.stream(DependentsMode.values()).filter(mode -> mode.name().equalsIgnoreCase(word)).findFirst();
    }

    private Component name(DependentsMode mode) {
        return Component.textOfChildren(Component.text(mode.name() + " ("), env.messages().name(mode), Component.text(")"));
    }

    private void gui(Call call) {
        var opener = env.profile().gui();
        if (opener.isEmpty() || call.player().isEmpty()) {
            call.reply().line(MessageKey.ERROR_PLAYER_ONLY);
            return;
        }
        env.main(call.reply(), () -> {
            if (!opener.get().open(call.player().get())) call.reply().line(MessageKey.GUI_ERROR);
        });
    }
}
