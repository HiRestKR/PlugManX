package kr.hirest.plugman.paper.data;

import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * The problems and notes of the registry checks and of the data reload, each with a stable id and its arguments. The
 * texts here are the defaults; the wiring may put the message catalogue in front of them ({@link Texts}).
 */
public enum DataProblem {
    MISSING_KEYS("registry-missing", "registry entries do not exist: %s"),
    UNSUPPORTED_REGISTRY("registry-unsupported", "entries of %s can only be registered at server start"),
    DUPLICATE_KEY("registry-duplicate", "registry entries are registered twice or exist already: %s"),
    PLAYERS_ONLINE("registry-players", "registry entries can only be registered while nobody is connected (players %s, connections %s)"),
    NOT_BUILT("registry-not-built", "%s cannot be built: %s (entries that refer to other new entries can only be registered at server start)"),
    NOT_SENDABLE("registry-not-sendable", "%s cannot be sent to a client: %s"),
    HANDLER_FAILED("registry-handler", "the registry handler for %s failed: %s"),
    MEMBER_MISSING("registry-member", "this server lacks a member that a registry write needs"),
    REGISTRY_OPEN("registry-open", "the registry %s is open"),
    WRITE_FAILED("registry-write", "the registry write failed and was undone: %s"),
    FORCED("registry-forced", "%s (registered until the next restart; tag sets inside keep the content of now, changes that other plugins"
        + " make to new entries are not applied, and code on other threads that read the registry at that moment may have failed)"),
    WAIT_BROKEN("data-wait", "an error of other code ended the wait for the reload, which went on: %s"),
    KEPT_OLD("data-kept", "the server kept its old data without naming an error"),
    LATE_FAILURE("data-late", "the new data is in use, but a later step of the reload failed: %s"),
    OTHER_RELOAD("data-other", "another data reload did not end within %s s"),
    RECIPE("data-recipe", "the recipe %s could not be put back: %s"),
    RECIPE_TAGS("data-recipe-tags", "these recipes were put back with the old content of their tags: %s"),
    HELP("data-help", "the help topics could not be put back: %s"),
    COMMANDS("data-commands", "the commands of %s could not be registered again: %s"),
    FINISHING("data-finishing", "a step after the failed one failed too: %s"),
    OLD_PACK("data-old-pack", "the old pack file %s could not be closed: %s");

    /** Turns a problem and its arguments into the finished line. */
    public interface Texts extends BiFunction<DataProblem, List<String>, String> {
    }

    private final String id;
    private final String english;

    DataProblem(String id, String english) {
        this.id = Objects.requireNonNull(id, "id");
        this.english = Objects.requireNonNull(english, "english");
    }

    /** Never changes; the part after {@code engine.} of a message key. */
    public String id() {
        return id;
    }

    /** The default text. */
    public String english(List<String> args) {
        return english.formatted(args.toArray());
    }

    /** The innermost cause as text. */
    public static String cause(Throwable thrown) {
        var root = thrown;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.toString();
    }
}
