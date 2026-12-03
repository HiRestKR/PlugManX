package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The subcommands: permission {@code plugman.<name>}, flags, what the words after it mean.
 */
enum Sub {
    HELP(Words.NONE, MessageKey.HELP_HELP),
    LIST(Words.NONE, MessageKey.HELP_LIST, "-v"),
    INFO(Words.PLUGIN, MessageKey.HELP_INFO),
    DEPS(Words.PLUGIN, MessageKey.HELP_DEPS),
    USAGE(Words.PLUGIN, MessageKey.HELP_USAGE),
    LOOKUP(Words.COMMAND, MessageKey.HELP_LOOKUP),
    LOAD(Words.FILE, MessageKey.HELP_LOAD, Args.DATA, Args.FORCE),
    UNLOAD(Words.PLUGIN, MessageKey.HELP_UNLOAD, Args.FORCE),
    RELOAD(Words.PLUGIN_OR_ALL, MessageKey.HELP_RELOAD, Args.DATA, Args.FORCE),
    RESTART(Words.PLUGIN_OR_ALL, MessageKey.HELP_RESTART, Args.DATA, Args.FORCE),
    ENABLE(Words.PLUGIN_OR_ALL, MessageKey.HELP_ENABLE, Args.FORCE),
    DISABLE(Words.PLUGIN_OR_ALL, MessageKey.HELP_DISABLE, Args.FORCE),
    DRYRUN(Words.DRYRUN, MessageKey.HELP_DRYRUN, Args.DATA, Args.FORCE),
    REPORT(Words.OPTIONAL, MessageKey.HELP_REPORT),
    CHECK(Words.PLUGIN_OR_ALL, MessageKey.HELP_CHECK, Args.FILE),
    DUMP(Words.NONE, MessageKey.HELP_DUMP),
    RELOADCONFIG(Words.NONE, MessageKey.HELP_RELOADCONFIG),
    RELOADMODE(Words.OPTIONAL, MessageKey.HELP_RELOADMODE),
    GUI(Words.NONE, MessageKey.HELP_GUI);

    enum Words { NONE, PLUGIN, PLUGIN_OR_ALL, FILE, COMMAND, DRYRUN, OPTIONAL }

    private final Words words;
    private final MessageKey help;
    private final List<String> flags;

    Sub(Words words, MessageKey help, String... flags) {
        this.words = words;
        this.help = help;
        this.flags = List.of(flags);
    }

    static Optional<Sub> of(String word) {
        return Arrays.stream(values()).filter(sub -> sub.word().equalsIgnoreCase(word)).findFirst();
    }

    String word() {
        return name().toLowerCase(Locale.ROOT);
    }

    String permission() {
        return "plugman." + word();
    }

    /**
     * Needed on top of {@link #permission} for {@code all}; a dry run has none.
     */
    Optional<String> allPermission() {
        return words == Words.PLUGIN_OR_ALL ? Optional.of(permission() + ".all") : Optional.empty();
    }

    /**
     * The operation this command runs.
     */
    Optional<Op> op() {
        return Arrays.stream(Op.values()).filter(op -> op.name().equals(name())).findFirst();
    }

    Words words() {
        return words;
    }

    MessageKey help() {
        return help;
    }

    List<String> flags() {
        return flags;
    }
}
