package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;

import java.util.List;
import java.util.Objects;

/**
 * Every text the leak probe puts into a {@link Holder}, one constant per sentence. A constant has a stable id (its name),
 * the names of its arguments and, for now, its English text; the platform maps the ids to message keys. Arguments are
 * class, field, thread and plugin names, numbers, or other constants of this enum; never the value of an object.
 *
 * <p>A <em>holder</em> constant has a {@code where} and a {@code detail} template; a <em>fragment</em> constant (no
 * {@code where}) is a phrase that is passed as an argument into another text. {@code {0}} is the first argument.
 */
public enum HolderText {
    GROUP_THREADS(null, "threads"),
    GROUP_WORKERS(null, "Bukkit workers"),
    GROUP_ASYNC_TASKS(null, "async tasks"),
    GROUP_LISTENERS(null, "event handlers"),
    GROUP_SERVICES(null, "services"),
    GROUP_CHANNELS(null, "plugin channels"),
    GROUP_ATTACHMENTS(null, "permission attachments"),
    GROUP_NETTY(null, "netty handlers"),
    GROUP_COMMANDS(null, "command nodes"),
    GROUP_WORLDS(null, "world generators"),
    GROUP_APPENDERS(null, "Log4j appenders"),
    GROUP_JUL(null, "JUL handlers"),
    GROUP_JMX(null, "JMX beans"),
    GROUP_THREAD_STACKS(null, "thread stacks"),
    REASON_NO_CLASS_LIST(null, "the jar of the plugin cannot be read"),

    PART_LISTENER(null, "listener {0}", "class"),
    PART_EXECUTOR(null, "executor {0}", "class"),
    PART_ENTRY(null, "an entry of the old plugin"),
    PART_SERVICE_CLASS(null, "the service class"),
    PART_SERVICE_PROVIDER(null, "its provider {0}", "class"),
    PART_SERVICE_PLUGIN(null, "its plugin"),
    WHO_PLAYER(null, "player {0}", "player"),
    WHO_CONSOLE(null, "the console"),
    KIND_COMMAND(null, "command"),
    KIND_REQUIREMENT(null, "requirement"),
    KIND_MODIFIER(null, "redirect modifier"),
    KIND_SUGGESTIONS(null, "suggestions"),
    KIND_BUKKIT_COMMAND(null, "Bukkit command"),
    KIND_BUKKIT_PLUGIN(null, "Bukkit command of plugin"),
    KIND_BUKKIT_EXECUTOR(null, "Bukkit command executor"),
    KIND_BUKKIT_COMPLETER(null, "Bukkit tab completer"),
    KIND_GENERATOR(null, "chunk generator"),
    KIND_BIOMES(null, "biome provider"),
    KIND_POPULATOR(null, "populator"),

    ROOT_PLUGIN(null, "plugin {0}", "plugin"),
    ROOT_CRAFT_SERVER(null, "CraftServer"),
    ROOT_MINECRAFT_SERVER(null, "MinecraftServer"),
    ROOT_ASYNC_TASKS(null, "async scheduler tasks"),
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
    BLIND_SPOTS(null, "thread locals, virtual threads, JDBC drivers, JDK internal caches, static fields of classes without a reached instance"),
    LIMIT_TIME(null, "time"),
    LIMIT_OBJECTS(null, "object count"),
    LIMIT_MEMORY(null, "memory"),

    THREAD_CLASS("thread {0}", "its class {1} belongs to the old plugin", "thread", "class"),
    THREAD_CONTEXT("thread {0}", "its context class loader is the old plugin's", "thread"),
    THREAD_STACK("thread {0}", "runs {1}", "thread", "class and method of the top frame that belongs to the plugin"),
    WORKER("Bukkit task {0}", "runs on thread {1} for the old plugin", "task id", "thread"),
    WORKER_NO_THREAD("Bukkit task {0}", "runs for the old plugin", "task id"),
    ASYNC_TASK("async scheduler task", "owned by the old plugin, {0}", "state"),
    LISTENER("event handler", "{0}, registered for plugin {1}", "part", "plugin"),
    SERVICE("service {0}", "{1} belongs to the old plugin", "service class", "part"),
    CHANNEL_IN("plugin channel {0}", "incoming listener {1} of the old plugin", "channel", "class"),
    CHANNEL_OUT("plugin channel", "outgoing channels {0} of the old plugin", "channels"),
    ATTACHMENT("permission attachment", "of {0}, plugin {1}", "who", "plugin"),
    NETTY("netty handler of {0}", "\"{1}\" is {2}", "player", "handler name", "class"),
    COMMAND("command /{0}", "its {1} {2} belongs to the old plugin", "label", "kind", "name"),
    COMMAND_REDIRECT("command /{0}", "redirect target /{1}: its {2} {3} belongs to the old plugin", "label", "target label", "kind", "name"),
    WORLD("world {0}", "{1} {2}", "world", "kind", "class"),
    APPENDER("Log4j appender {0}", "{1} is attached to the log", "appender", "class"),
    JUL_HANDLER("JUL handler", "{0} is attached to a logger", "class"),
    JMX_BEAN("JMX bean {0}", "its class belongs to the old plugin", "object name"),
    NOT_CHECKED_TIME("leak probe", "not checked: {0} (time limit)", "groups"),
    NOT_CHECKED_FAILED("leak probe", "not checked: {0} ({1})", "group", "exception class"),
    MORE_HOLDERS("leak probe", "more holders were found than are listed"),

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
