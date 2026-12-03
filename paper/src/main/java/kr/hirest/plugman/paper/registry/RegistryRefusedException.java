package kr.hirest.plugman.paper.registry;

import kr.hirest.plugman.paper.data.DataProblem;

import java.util.List;
import java.util.Objects;

/**
 * The registry entries of a plugin cannot be had, so the load must be refused. The registries are as before, except for
 * what {@link #residues()} names; an empty list is the rule. Thrown before the plugin is constructed. Any thread.
 */
public final class RegistryRefusedException extends Exception {
    public enum Kind {
        /** Entries do not exist and {@code --force} was not given. */
        MISSING_KEYS,
        /** Entries of a registry that is never written while the server runs. */
        UNSUPPORTED_REGISTRY,
        /** A key is registered twice, or its value already belongs to an entry. */
        DUPLICATE_KEY,
        /** Somebody is connected, or is connecting. */
        PLAYERS_ONLINE,
        /** The value cannot be built, or cannot be sent to a client. */
        INVALID_VALUE,
        /** The handler of the plugin threw. */
        HANDLER_FAILED,
        /** This server lacks a member that the write or its undo needs, or the registry is open. */
        UNAVAILABLE,
        /** The write failed and was undone. */
        WRITE_FAILED
    }

    private final transient Kind kind;
    private final transient DataProblem problem;
    private final transient List<String> args;
    private final transient List<String> keys;
    private final transient List<String> residues;

    RegistryRefusedException(Kind kind, List<String> keys, Throwable cause, DataProblem problem, String... args) {
        this(kind, keys, cause, List.of(), problem, args);
    }

    RegistryRefusedException(Kind kind, List<String> keys, Throwable cause, List<String> residues, DataProblem problem, String... args) {
        super(problem.english(List.of(args)), cause);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.problem = problem;
        this.args = List.of(args);
        this.keys = List.copyOf(keys);
        this.residues = List.copyOf(residues);
    }

    public Kind kind() {
        return kind;
    }

    /** The entries in question, as {@code <registry> <key>}. */
    public List<String> keys() {
        return keys;
    }

    /** What an undo could not put back. */
    public List<String> residues() {
        return residues;
    }

    public DataProblem problem() {
        return problem;
    }

    /** The finished line for the user. */
    public String text(DataProblem.Texts texts) {
        return texts.apply(problem, args);
    }
}
