package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * help, list, info, deps, usage and lookup. They read the plugin list on the main thread and change nothing.
 */
final class QueryCommands {
    private static final Logger LOG = LoggerFactory.getLogger(QueryCommands.class);
    private static final JoinConfiguration COMMA = JoinConfiguration.separator(Component.text(", "));

    private final CommandEnv env;

    QueryCommands(CommandEnv env) {
        this.env = env;
    }

    void register(Map<Sub, Consumer<Call>> handlers) {
        handlers.put(Sub.HELP, this::help);
        handlers.put(Sub.LIST, this::list);
        handlers.put(Sub.INFO, this::info);
        handlers.put(Sub.DEPS, this::deps);
        handlers.put(Sub.USAGE, this::usage);
        handlers.put(Sub.LOOKUP, this::lookup);
    }

    private void help(Call call) {
        var label = env.profile().label();
        call.reply().body(MessageKey.HELP_HEADER);
        var operations = false;
        for (var sub : Sub.values()) {
            if (sub == Sub.GUI && env.profile().gui().isEmpty() || !call.permitted().contains(sub)) continue;
            call.reply().body(sub.help(), label);
            operations |= sub.flags().contains(Args.FORCE);
        }
        if (operations) call.reply().body(env.profile().data() ? MessageKey.HELP_FLAGS : MessageKey.HELP_FLAGS_VELOCITY);
    }

    private void list(Call call) {
        env.main(call.reply(), () -> {
            var plugins = List.copyOf(env.platform().plugins());
            if (plugins.isEmpty()) call.reply().line(MessageKey.LIST_NONE);
            for (var kind : List.of(PluginKind.PAPER, PluginKind.BUKKIT, PluginKind.VELOCITY)) {
                var names = plugins.stream().filter(info -> info.kind() == kind)
                    .sorted(Comparator.comparing(info -> info.id().name(), String.CASE_INSENSITIVE_ORDER))
                    .map(info -> name(info, call.args().has("-v"))).toList();
                if (names.isEmpty()) continue;
                call.reply().line(switch (kind) {
                    case PAPER -> MessageKey.LIST_PAPER;
                    case BUKKIT -> MessageKey.LIST_BUKKIT;
                    case VELOCITY -> MessageKey.LIST_VELOCITY;
                }, names.size(), Component.join(COMMA, names));
            }
        });
    }

    private Component name(PluginInfo info, boolean version) {
        Object name = version ? env.messages().get(MessageKey.LIST_VERSIONED, info.id().name(), info.version()) : info.id().name();
        return env.messages().get(info.state() == PluginState.ENABLED ? MessageKey.LIST_ENABLED : MessageKey.LIST_DISABLED, name);
    }

    private void info(Call call) {
        onPlugin(call, (plugins, info) -> {
            var messages = env.messages();
            var lines = new ArrayList<Component>();
            Component status = messages.name(info.state());
            if (info.isProtected()) status = Component.join(COMMA, status, messages.get(MessageKey.STATUS_PROTECTED));
            lines.add(messages.get(MessageKey.INFO_HEADER, info.id().name()));
            lines.add(messages.get(MessageKey.INFO_STATUS, status));
            add(lines, MessageKey.INFO_VERSION, info.version());
            lines.add(messages.get(MessageKey.INFO_KIND, messages.name(info.kind())));
            add(lines, MessageKey.INFO_AUTHORS, String.join(", ", info.authors()));
            add(lines, MessageKey.INFO_DESCRIPTION, info.description());
            add(lines, MessageKey.INFO_DEPENDS, Names.join(info.required()));
            add(lines, MessageKey.INFO_SOFTDEPENDS, Names.join(info.optional()));
            add(lines, MessageKey.INFO_USED_BY, users(plugins, info));
            var jar = env.jarLine(info.jar());
            add(lines, jar.key(), jar.text());
            call.reply().body(lines);
        });
    }

    /**
     * The link report comes from an async task; when it fails, the line is left out and the cause is logged.
     */
    private void deps(Call call) {
        onPlugin(call, (plugins, info) -> {
            var others = plugins.stream().filter(other -> other.state() == PluginState.ENABLED && !other.id().equals(info.id())).toList();
            env.async(call.reply(), () -> env.then(call.reply(), links(info, others), linked -> {
                var lines = new ArrayList<Component>();
                lines.add(env.messages().get(MessageKey.DEPS_HEADER, info.id().name()));
                add(lines, MessageKey.DEPS_DEPENDS, Names.join(info.required()));
                add(lines, MessageKey.DEPS_SOFTDEPENDS, Names.join(info.optional()));
                add(lines, MessageKey.DEPS_USED_BY, users(plugins, info));
                add(lines, MessageKey.DEPS_LINKED, Names.join(linked));
                if (lines.size() == 1) lines.add(env.messages().get(MessageKey.LIST_NONE));
                call.reply().body(lines);
            }));
        });
    }

    private CompletableFuture<Collection<PluginId>> links(PluginInfo info, List<PluginInfo> others) {
        if (info.state() != PluginState.ENABLED) return CompletableFuture.completedFuture(List.of());
        return env.platform().linkage().users(info, info.jar(), others).handle((report, error) -> {
            if (error == null) return report.users().keySet();
            LOG.warn("Cannot find out which plugins use {}", info.id(), error);
            return List.of();
        });
    }

    private void usage(Call call) {
        onPlugin(call, (plugins, info) -> {
            var labels = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            labels.addAll(info.commands());
            env.platform().commandOwners().forEach((label, owner) -> {
                if (owner.equals(info.id())) labels.add(label);
            });
            var shown = labels.stream().filter(label -> !label.contains(":") || !labels.contains(label.substring(label.indexOf(':') + 1)))
                .collect(Collectors.joining(", "));
            if (shown.isEmpty()) call.reply().line(MessageKey.USAGE_NO_COMMANDS);
            else call.reply().line(MessageKey.USAGE_USAGE, shown);
        });
    }

    private void lookup(Call call) {
        var typed = call.args().words().getFirst();
        var label = typed.startsWith("/") && typed.length() > 1 ? typed.substring(1) : typed;
        env.main(call.reply(), () -> {
            var owner = env.platform().commandOwners().entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(label))
                .map(entry -> entry.getValue()).findFirst().or(() -> declaring(label));
            if (owner.isPresent()) call.reply().line(MessageKey.LOOKUP_FOUND, label, owner.get().name());
            else call.reply().line(MessageKey.LOOKUP_NOT_FOUND, label);
        });
    }

    private Optional<PluginId> declaring(String label) {
        return env.platform().plugins().stream().filter(info -> info.state() == PluginState.ENABLED)
            .filter(info -> info.commands().stream().anyMatch(label::equalsIgnoreCase)).map(PluginInfo::id).findFirst();
    }

    // ---- inside ----

    private void onPlugin(Call call, BiConsumer<List<PluginInfo>, PluginInfo> job) {
        env.main(call.reply(), () -> {
            var plugins = List.copyOf(env.platform().plugins());
            Names.require(call.reply(), plugins, call.args().text()).ifPresent(info -> job.accept(plugins, info));
        });
    }

    private void add(List<Component> lines, MessageKey key, String value) {
        if (!value.isBlank()) lines.add(env.messages().get(key, value));
    }

    /**
     * Plugins that declare a dependency on this one, by its name or a name it provides.
     */
    private static String users(List<PluginInfo> plugins, PluginInfo info) {
        return plugins.stream().filter(other -> !other.id().equals(info.id()))
            .filter(other -> Arrays.asList(other.required(), other.optional()).stream().anyMatch(ids -> ids.stream().anyMatch(id ->
                id.equals(info.id()) || info.provides().stream().anyMatch(id.name()::equalsIgnoreCase))))
            .map(other -> other.id().name()).collect(Collectors.joining(", "));
    }
}
