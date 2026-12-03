package kr.hirest.plugman.velocity.internals;

import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * One proxy member that PlugManX Velocity depends on, as one line of {@code internals.txt}.
 *
 * <p>{@code type} is the field type or the method return type as a simple class name; {@code params} is
 * {@code (A,B)} or {@link #ANY}. Every member is reached through a handle of {@link VelocityInternals}, whatever its real
 * visibility is. Pure data: touches no proxy class.
 */
public record Member(Kind kind, boolean isStatic, boolean required, String owner, String name, String params, String type) {
    /** Any overload; the return type is not compared. */
    public static final String ANY = "(*)";
    /** Name of a constructor. */
    public static final String INIT = "<init>";

    public enum Kind { CLASS, FIELD, SETTER, METHOD, CONSTRUCTOR }

    public Member {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(name, "name");
    }

    /** {@code owner} for a class, otherwise {@code owner#name}; a setter has {@code =} after the name. Overloads share a key. */
    public String key() {
        return switch (kind) {
            case CLASS -> owner;
            case SETTER -> owner + "#" + name + "=";
            default -> owner + "#" + name;
        };
    }

    /**
     * Reads {@code class <owner>}, {@code field [static] <owner> <name> <Type>}, {@code setter <owner> <name> <Type>},
     * {@code method [static] <owner> <name> (<Param>,...) <Return>} or {@code ctor <owner> (<Param>,...)}.
     *
     * @throws IllegalArgumentException when the line is not of that shape
     */
    public static Member parse(String line, boolean required) {
        var t = line.trim().split("\\s+");
        try {
            var kind = t[0];
            if (kind.equals("class")) return new Member(Kind.CLASS, false, required, last(t, 1), "", null, null);
            var i = 1;
            var isStatic = t[i].equals("static");
            if (isStatic) i++;
            var owner = t[i++];
            return switch (kind) {
                case "field" -> new Member(Kind.FIELD, isStatic, required, owner, t[i], null, last(t, i + 1));
                case "setter" -> new Member(Kind.SETTER, false, required, owner, t[i], null, last(t, i + 1));
                case "method" -> {
                    var params = t[i + 1];
                    if (!params.startsWith("(") || !params.endsWith(")")) throw new IllegalArgumentException("parameters " + params);
                    var type = params.equals(ANY) ? null : last(t, i + 2);
                    if (type == null) last(t, i + 1);
                    yield new Member(Kind.METHOD, isStatic, required, owner, t[i], params, type);
                }
                case "ctor" -> new Member(Kind.CONSTRUCTOR, false, required, owner, INIT, last(t, i), null);
                default -> throw new IllegalArgumentException("kind is " + kind);
            };
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("cannot read internals line '" + line.trim() + "': " + e.getMessage(), e);
        }
    }

    /** The token at {@code index}, which must be the last one. */
    private static String last(String[] tokens, int index) {
        if (index >= tokens.length) throw new IllegalArgumentException("a part is missing");
        if (index != tokens.length - 1) throw new IllegalArgumentException("too many parts");
        return tokens[index];
    }

    /** Simple names of parameter types joined as {@code (A,B)}, the form of {@link #params()}. */
    public static String paramText(Class<?>[] types) {
        return Arrays.stream(types).map(Class::getSimpleName).collect(Collectors.joining(",", "(", ")"));
    }
}
