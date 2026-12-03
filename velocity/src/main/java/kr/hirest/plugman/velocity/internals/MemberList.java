package kr.hirest.plugman.velocity.internals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The members PlugManX Velocity needs: {@code internals.txt} in this package, sections {@code @required} and
 * {@code @optional}. Required: if one is missing, load, unload and reload stay off. Optional: only a documented
 * fallback is lost (map swaps other than the plugin instances, channels, packets, permissions, command tree, statics).
 * Any thread; touches no proxy class.
 */
public final class MemberList {
    private static volatile List<Member> standard;

    private MemberList() {
    }

    /** The list shipped in the jar, read once. */
    public static List<Member> standard() {
        var list = standard;
        if (list == null) {
            try (var in = MemberList.class.getResourceAsStream("internals.txt")) {
                if (in == null) throw new IllegalStateException("internals.txt is missing from the PlugManX jar");
                list = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            standard = list;
        }
        return list;
    }

    /**
     * @throws IllegalArgumentException for a line that cannot be read or one that comes before the first section
     */
    public static List<Member> parse(String text) {
        var members = new ArrayList<Member>();
        Boolean required = null;
        for (var line : text.lines().toList()) {
            var trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.equals("@required")) required = true;
            else if (trimmed.equals("@optional")) required = false;
            else if (required == null) throw new IllegalArgumentException("line before @required or @optional: " + trimmed);
            else members.add(Member.parse(trimmed, required));
        }
        return List.copyOf(members);
    }
}
