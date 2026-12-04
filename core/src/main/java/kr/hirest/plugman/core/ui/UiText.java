package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Skip;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Keeps foreign text short: one line, 200 characters, at most 12 lines of a kind. Colours never come from it, because it
 * is only given to {@link Messages} as a string. Any thread.
 */
final class UiText {
    static final int MAX_TEXT = 200;
    static final int MAX_LINES = 12;
    static final int MAX_LABEL = 20;
    static final int MAX_QUERY = 32;
    private static final Pattern NOT_PRINTED = Pattern.compile("[\\p{Cc}\\x{2028}\\x{2029}]+");

    private UiText() {
    }

    static String cut(String text) {
        return cut(plain(text), MAX_TEXT, "…");
    }

    /**
     * The name for a button.
     */
    static String label(String name) {
        return cut(plain(name), MAX_LABEL, "…");
    }

    static String query(String typed) {
        return cut(plain(typed).strip(), MAX_QUERY, "").strip();
    }

    private static String plain(String text) {
        return NOT_PRINTED.matcher(text).replaceAll(" ").replace('§', '&');
    }

    /**
     * At most {@code limit} characters with the end mark; a surrogate pair is never split.
     */
    private static String cut(String text, int limit, String end) {
        if (text.length() <= limit) return text;
        var length = limit - end.length();
        if (Character.isHighSurrogate(text.charAt(length - 1))) length--;
        return text.substring(0, length) + end;
    }

    static String names(Collection<PluginId> ids) {
        return ids.stream().map(id -> cut(id.name())).collect(Collectors.joining(", "));
    }

    static Reason cut(Reason reason) {
        return new Reason(reason.key(), reason.args().stream().map(arg -> switch (arg) {
            case String text -> cut(text);
            case Reason inner -> cut(inner);
            default -> arg;
        }).toList());
    }

    /**
     * The same result with every foreign text cut.
     */
    static Result cut(Result result) {
        return new Result(result.op(), result.success(), result.outcomes(),
            result.skipped().stream().map(skip -> new Skip(skip.id(), cut(skip.reason()))).toList(), result.rolledBack(),
            result.failures().stream().map(failure -> new Failure(failure.step(), failure.id(), cut(failure.message()),
                cut(failure.residues()), failure.crashDump())).toList(),
            result.timings(), result.cleaned(), cut(result.residues()),
            result.notApplied().stream().map(found -> new FeatureFinding(found.plugin(), found.feature(), found.support(), cut(found.evidence()))).toList(),
            result.resent(), result.resendSkipped(), result.at());
    }

    private static List<String> cut(List<String> texts) {
        return texts.stream().map(UiText::cut).toList();
    }

    /**
     * The body lines of a screen with every gray turned white: the client draws no panel behind the body, so gray is hard
     * to read over the blurred game. Green, red and yellow keep their meaning. Texts shared with the console and the chat
     * keep their gray there.
     */
    static List<Component> readable(List<Component> lines) {
        return lines.stream().map(UiText::readable).toList();
    }

    private static Component readable(Component line) {
        var gray = line.color() == NamedTextColor.GRAY || line.color() == NamedTextColor.DARK_GRAY;
        var children = line.children().stream().map(UiText::readable).toList();
        return (gray ? line.color(NamedTextColor.WHITE) : line).children(children);
    }

    /**
     * Adds at most 12 lines, then how many there are more.
     */
    static <T> void capped(Messages messages, List<Component> lines, Collection<T> all, Function<T, Component> line) {
        all.stream().limit(MAX_LINES).map(line).forEach(lines::add);
        if (all.size() > MAX_LINES) lines.add(messages.get(MessageKey.GUI_MORE, all.size() - MAX_LINES));
    }
}
