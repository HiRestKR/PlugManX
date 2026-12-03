package kr.hirest.plugman.velocity.probe;

import java.util.regex.Pattern;

/**
 * Makes a name that a plugin chose fit to be shown: thread names, handler names, channel and bean names can carry a host,
 * a user name or a token. Anything that looks like an address, a user at a host, or a long token is cut out, and what is
 * left is shortened. Class and field names are not passed through here; they are shown as they are.
 */
public final class Masking {
    static final int MAX_LENGTH = 64;
    private static final String CUT = "...";
    private static final Pattern ADDRESS = Pattern.compile("\\S*://\\S*");
    private static final Pattern AT_HOST = Pattern.compile("\\S*@\\S+");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9+/=]{24,}|[A-Za-z0-9_-]{32,}|\\b[0-9a-fA-F]{16,}\\b");

    private Masking() {
    }

    public static String safe(String name) {
        if (name == null) return "none";
        var cut = TOKEN.matcher(AT_HOST.matcher(ADDRESS.matcher(name).replaceAll(CUT)).replaceAll(CUT)).replaceAll(CUT);
        return cut.length() <= MAX_LENGTH ? cut : cut.substring(0, MAX_LENGTH - CUT.length()) + CUT;
    }
}
