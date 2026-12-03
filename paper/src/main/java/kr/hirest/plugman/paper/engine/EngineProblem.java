package kr.hirest.plugman.paper.engine;

import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * The problems the engine names itself, each with a stable id and its arguments. The texts here are the defaults; the
 * wiring may put the message catalogue in front of them ({@link Texts}). What the server, the JDK or a plugin throws is
 * not listed: that text is passed on as it is.
 */
public enum EngineProblem {
    SERVER_JAR("server-jar", "it is a server jar, not a plugin"),
    NO_DESCRIPTOR("no-descriptor", "it has neither paper-plugin.yml nor plugin.yml, so it is not a plugin"),
    UNKNOWN_DESCRIPTOR("unknown-descriptor", "unknown descriptor type %s"),
    SPARK("spark", "the spark plugin is not loaded: this server bundles spark"),
    DAMAGED_ENTRY("damaged-entry", "damaged entry %s: %s"),
    WRONG_CHECKSUM("wrong-checksum", "damaged entry %s: wrong checksum"),
    MISSING_CLASS("missing-class", "the %s %s is not in the jar"),
    NOT_A_CLASS("not-a-class", "the %s %s is not a class file"),
    NEWER_JAVA("newer-java", "the %s %s needs Java %s, the server runs Java %s"),
    DISABLED_ITSELF("disabled-itself", "the plugin disabled itself while it was enabling"),
    STILL_ENABLED("still-enabled", "the server did not disable the plugin, it was disabled directly"),
    ALREADY_DISABLED("already-disabled", "%s is already disabled"),
    NOT_LISTED("not-listed", "%s is not listed"),
    OTHERS_ENABLED("others-enabled", "another plugin was enabled meanwhile, so permissions and recipes registered in code stay"),
    CHILDREN_KEPT("children-kept", "merged child commands of %s stay, because client command trees were being built all the time"),
    NO_DATA_RELOAD("no-data-reload", "the data reload is not available");

    /** Turns a problem and its arguments into the finished line. */
    public interface Texts extends BiFunction<EngineProblem, List<String>, String> {
    }

    /** A check found this problem. */
    static final class Found extends Exception {
        private final transient EngineProblem problem;
        private final transient List<String> args;

        Found(EngineProblem problem, String... args) {
            super(problem.english(List.of(args)));
            this.problem = problem;
            this.args = List.of(args);
        }

        String text(Texts texts) {
            return texts.apply(problem, args);
        }

        EngineProblem problem() {
            return problem;
        }
    }

    private final String id;
    private final String english;

    EngineProblem(String id, String english) {
        this.id = Objects.requireNonNull(id, "id");
        this.english = Objects.requireNonNull(english, "english");
    }

    /** Never changes; the part after {@code engine.} of a message key. */
    public String id() {
        return id;
    }

    /** True when the first argument says what a class is for the plugin: main class, plugin loader or bootstrapper. */
    public boolean role() {
        return this == MISSING_CLASS || this == NOT_A_CLASS || this == NEWER_JAVA;
    }

    /** The default text. */
    public String english(List<String> args) {
        return english.formatted(args.toArray());
    }
}
