package kr.hirest.plugman.velocity.probe;

import kr.hirest.plugman.core.platform.Holder;

import java.util.List;
import java.util.Objects;

/**
 * Every text the leak probe puts into a {@link Holder}, one constant per sentence. The message catalogue has them as
 * {@code HOLDER_<NAME>_WHERE} and {@code _DETAIL}, a phrase as {@code HOLDER_<NAME>}; the English text is used without a
 * catalogue. Arguments are class, field, thread and plugin names, numbers, or other constants of this enum; never the value
 * of an object.
 *
 * <p>A <em>holder</em> constant has a {@code where} and a {@code detail} template; a <em>fragment</em> constant (no
 * {@code where}) is a phrase that is passed as an argument into another text. {@code {0}} is the first argument.
 */
public enum HolderText {
    GROUP_THREAD_STACKS(null, "thread stacks"),
    GROUP_THREADS(null, "threads"),
    GROUP_LOADER_LIST(null, "class loader list of the proxy"),
    GROUP_EVENT_CACHES(null, "event caches"),
    GROUP_PERMISSION_FUNCTIONS(null, "permission functions"),
    GROUP_STATICS(null, "callbacks, translators, adapters and boss bars"),
    REASON_NO_CLASS_LIST(null, "the jar of the plugin cannot be read"),

    ROOT_PLUGIN(null, "plugin {0}", "plugin"),
    ROOT_PROXY(null, "the proxy"),
    EDGE_STATIC(null, "static {0}", "field"),
    EDGE_KEY(null, "{0} key", "collection class"),
    EDGE_VALUE(null, "{0} value", "collection class"),
    EDGE_ELEMENT(null, "{0} element", "collection class"),
    EDGE_ARRAY(null, "array element"),
    EDGE_OPTIONAL(null, "Optional value"),
    EDGE_ATOMIC(null, "AtomicReference value"),
    END_CLASS(null, "{0} (class)", "class"),
    END_LOADER(null, "the old plugin's class loader"),
    PATH_ELIDED(null, "... {0} more ...", "count"),
    BLIND_SPOTS_PROXY(null, "thread locals, virtual threads, queues of executors, JDBC drivers, JDK internal caches"),
    LIMIT_TIME(null, "time"),
    LIMIT_OBJECTS(null, "object count"),
    LIMIT_MEMORY(null, "memory"),

    THREAD_CLASS("thread {0}", "its class {1} belongs to the old plugin", "thread", "class"),
    THREAD_CONTEXT("thread {0}", "its context class loader is the old plugin's", "thread"),
    REGISTRY("{0}", "{1} entries of the old plugin", "group", "count"),
    THREAD_STACK("thread {0}", "runs {1}", "thread", "class and method of the top frame that belongs to the plugin"),
    LINKED("plugin {0}", "uses the old plugin's class {1}", "plugin", "class"),
    NOT_CHECKED_FAILED("leak probe", "not checked: {0} ({1})", "group", "reason"),

    WALK_PATH("{0}", "{1}", "root", "path"),
    WALK_NOT_FOUND("walk", "holder not found, checked {0} objects (skipped {1}); not visible to the walk: {2}", "checked", "skipped", "blind spots"),
    WALK_LIMIT("walk", "stopped at the {0} limit after {1} objects (skipped {2})", "limit", "checked", "skipped");

    /** Texts of a message catalogue in front of the English ones. Any thread. */
    @FunctionalInterface
    public interface Texts {
        /**
         * @param args the arguments of this part, in order; those of {@code where} come first in the full list
         * @return the finished text, or null when the catalogue has none
         */
        String text(HolderText text, boolean where, List<String> args);
    }

    private static volatile Texts catalogue;

    private final String where;
    private final String detail;
    private final List<String> arguments;

    HolderText(String where, String detail, String... arguments) {
        this.where = where;
        this.detail = Objects.requireNonNull(detail);
        this.arguments = List.of(arguments);
    }

    /** From now on the catalogue is asked first; null ends that. */
    public static void catalogue(Texts texts) {
        catalogue = texts;
    }

    /** True for a phrase that is only ever an argument of another text. */
    public boolean fragment() {
        return where == null;
    }

    /** What each argument stands for, in order; for documentation and for the mapping to message keys. */
    public List<String> argumentNames() {
        return arguments;
    }

    /** The English template of the {@code where} part, or {@code null} for a fragment. */
    public String whereTemplate() {
        return where;
    }

    /** The English template of the {@code detail} part, or the whole phrase of a fragment. */
    public String detailTemplate() {
        return detail;
    }

    /** The phrase of a fragment with its arguments filled in. */
    public String text(Object... args) {
        return part(false, args);
    }

    /** A holder made of this text; the arguments fill both parts. */
    public Holder holder(boolean certain, Object... args) {
        if (where == null) throw new IllegalStateException(name() + " is a fragment");
        return new Holder(part(true, args), part(false, args), certain);
    }

    private String part(boolean first, Object[] args) {
        var template = first ? where : detail;
        var texts = catalogue;
        if (texts == null) return render(template, args);
        var from = first || where == null ? 0 : slots(where, 0);
        var to = slots(template, from);
        var own = new java.util.ArrayList<String>();
        for (var i = from; i < to; i++) own.add(args[i] instanceof HolderText phrase ? phrase.text() : String.valueOf(args[i]));
        var found = texts.text(this, first, own);
        return found == null ? render(template, args) : found;
    }

    /** One more than the highest argument of the template, at least {@code least}. */
    private static int slots(String template, int least) {
        var count = least;
        for (var i = 0; i + 2 < template.length(); i++) {
            if (template.charAt(i) == '{' && template.charAt(i + 2) == '}' && Character.isDigit(template.charAt(i + 1))) {
                count = Math.max(count, template.charAt(i + 1) - '0' + 1);
            }
        }
        return count;
    }

    private static String render(String template, Object[] args) {
        var out = new StringBuilder(template.length() + 16);
        for (var i = 0; i < template.length(); i++) {
            var ch = template.charAt(i);
            if (ch == '{' && i + 2 < template.length() && template.charAt(i + 2) == '}' && Character.isDigit(template.charAt(i + 1))) {
                var argument = args[template.charAt(i + 1) - '0'];
                out.append(argument instanceof HolderText phrase ? phrase.text() : String.valueOf(argument));
                i += 2;
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }
}
