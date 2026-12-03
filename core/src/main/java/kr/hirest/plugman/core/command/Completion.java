package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Completes the last word of the root command. Names with spaces come word by word. Nothing that the actor may not run
 * is offered, and no protected plugin for an operation.
 */
final class Completion {
    private final CommandProfile profile;
    private final CompletionCache cache;

    Completion(CommandProfile profile, CompletionCache cache) {
        this.profile = profile;
        this.cache = cache;
    }

    List<String> suggest(Predicate<String> may, List<String> args) {
        var view = cache.view();
        if (args.size() < 2) return matching(subs(may), args.isEmpty() ? "" : args.getFirst());
        var sub = Sub.of(args.getFirst());
        if (sub.isEmpty() || !may.test(sub.get().permission())) return List.of();
        var before = args.subList(1, args.size() - 1).stream().filter(word -> !word.isBlank()).toList();
        var words = before.stream().filter(word -> !Args.isFlag(word)).toList();
        return matching(candidates(sub.get(), may, view, before, words), args.getLast());
    }

    private Collection<String> candidates(Sub sub, Predicate<String> may, CompletionCache.View view, List<String> before, List<String> words) {
        var found = new ArrayList<String>();
        var all = sub == Sub.DRYRUN || sub.allPermission().filter(may).isPresent();
        switch (sub) {
            case DRYRUN -> {
                var op = words.isEmpty() ? Optional.<Op>empty() : Sub.of(words.getFirst()).flatMap(Sub::op);
                if (words.isEmpty()) Arrays.stream(Op.values()).forEach(value -> found.add(value.name().toLowerCase(Locale.ROOT)));
                var name = op.isPresent() ? words.subList(1, words.size()) : words;
                found.addAll(nextWords(targets(op.orElse(Op.RELOAD), view), name));
                if (name.isEmpty() && op.map(Completion::takesAll).orElse(true)) found.add("all");
            }
            case LOOKUP -> {
                if (words.isEmpty()) found.addAll(view.labels());
            }
            case RELOADMODE -> {
                if (words.isEmpty()) Arrays.stream(DependentsMode.values()).forEach(mode -> found.add(mode.name()));
            }
            case REPORT -> {
                if (words.isEmpty()) found.addAll(List.of("last", "leaks"));
                found.addAll(nextWords(names(view, entry -> true), words));
            }
            case INFO, DEPS, USAGE, CHECK -> found.addAll(nextWords(names(view, entry -> true), words));
            case LOAD, UNLOAD, RELOAD, RESTART, ENABLE, DISABLE -> found.addAll(nextWords(targets(sub.op().orElseThrow(), view), words));
            case HELP, LIST, DUMP, RELOADCONFIG, GUI -> {
            }
        }
        if (all && sub != Sub.DRYRUN && words.isEmpty()) found.add("all");
        if (sub.words() == Sub.Words.NONE || !words.isEmpty()) found.addAll(flags(sub, before));
        return found;
    }

    private static boolean takesAll(Op op) {
        return op != Op.LOAD && op != Op.UNLOAD;
    }

    private List<String> targets(Op op, CompletionCache.View view) {
        return switch (op) {
            case LOAD -> cache.loadable();
            case ENABLE -> names(view, entry -> !entry.isProtected() && entry.state() == PluginState.DISABLED);
            case DISABLE -> names(view, entry -> !entry.isProtected() && entry.state() == PluginState.ENABLED);
            case UNLOAD, RELOAD, RESTART -> names(view, entry -> !entry.isProtected());
        };
    }

    private List<String> flags(Sub sub, List<String> before) {
        return sub.flags().stream().filter(flag -> profile.data() || !flag.equals(Args.DATA))
            .filter(flag -> before.stream().noneMatch(flag::equalsIgnoreCase)).toList();
    }

    private static List<String> names(CompletionCache.View view, Predicate<CompletionCache.Entry> wanted) {
        return view.plugins().stream().filter(wanted).map(CompletionCache.Entry::name).toList();
    }

    /**
     * Of every name that starts with the words typed so far, the word that comes next.
     */
    private static List<String> nextWords(List<String> names, List<String> typed) {
        var next = new ArrayList<String>();
        for (var name : names) {
            var parts = name.trim().split("\\s+");
            if (parts.length <= typed.size()) continue;
            var fits = true;
            for (var i = 0; i < typed.size() && fits; i++) fits = parts[i].equalsIgnoreCase(typed.get(i));
            if (fits) next.add(parts[typed.size()]);
        }
        return next;
    }

    private Collection<String> subs(Predicate<String> may) {
        return Arrays.stream(Sub.values()).filter(sub -> sub != Sub.GUI || profile.gui().isPresent())
            .filter(sub -> may.test(sub.permission())).map(Sub::word).toList();
    }

    private static List<String> matching(Collection<String> candidates, String typed) {
        var start = typed.toLowerCase(Locale.ROOT);
        var found = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        candidates.stream().filter(word -> word.toLowerCase(Locale.ROOT).startsWith(start)).forEach(found::add);
        return List.copyOf(found);
    }
}
