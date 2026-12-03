package kr.hirest.plugman.paper.check;

import java.util.Arrays;
import java.util.Objects;

/**
 * One server member that PlugManX Paper depends on, as one line of {@code internals.txt}.
 *
 * <p>{@code type} is the field type or the method return type as a simple class name; {@code params} is
 * {@code (A,B)} or {@link #ANY}. A private member ({@code priv}) is reached through a handle of {@link Internals},
 * a public one is called directly. Pure data: touches no server class.
 */
public record Member(Kind kind, boolean priv, boolean isStatic, boolean required, String owner, String name,
                     String params, String type) {
    /** Any overload; the return type is not compared. */
    public static final String ANY = "(*)";
    /** Name of a constructor. */
    public static final String INIT = "<init>";

    public enum Kind { CLASS, FIELD, METHOD, CONSTRUCTOR }

    public Member {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(name, "name");
    }

    /** {@code owner} for a class, otherwise {@code owner#name}. Overloads share a key. */
    public String key() {
        return kind == Kind.CLASS ? owner : owner + "#" + name;
    }

    /**
     * Reads {@code class <owner>}, {@code field <pub|priv> [static] <owner> <name> <Type>},
     * {@code method <pub|priv> [static] <owner> <name> (<Param>,...) <Return>} or
     * {@code ctor <pub|priv> <owner> (<Param>,...)}.
     *
     * @throws IllegalArgumentException when the line is not of that shape
     */
    public static Member parse(String line, boolean required) {
        var t = line.trim().split("\\s+");
        try {
            var kind = t[0];
            if (kind.equals("class")) return new Member(Kind.CLASS, false, false, required, last(t, 1), "", null, null);
            var priv = switch (t[1]) {
                case "pub" -> false;
                case "priv" -> true;
                default -> throw new IllegalArgumentException("access is " + t[1]);
            };
            var i = 2;
            var isStatic = t[i].equals("static");
            if (isStatic) i++;
            var owner = t[i++];
            return switch (kind) {
                case "field" -> new Member(Kind.FIELD, priv, isStatic, required, owner, t[i], null, last(t, i + 1));
                case "method" -> {
                    var params = t[i + 1];
                    if (!params.startsWith("(") || !params.endsWith(")")) throw new IllegalArgumentException("parameters " + params);
                    var type = params.equals(ANY) ? null : last(t, i + 2);
                    if (type == null) last(t, i + 1);
                    yield new Member(Kind.METHOD, priv, isStatic, required, owner, t[i], params, type);
                }
                case "ctor" -> new Member(Kind.CONSTRUCTOR, priv, false, required, owner, INIT, last(t, i), null);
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
    static String paramText(Class<?>[] types) {
        return Arrays.stream(types).map(Class::getSimpleName).collect(java.util.stream.Collectors.joining(",", "(", ")"));
    }
}
