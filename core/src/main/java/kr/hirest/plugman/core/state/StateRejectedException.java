package kr.hirest.plugman.core.state;

/**
 * A value that cannot be handed over. It holds strings only and has no stack trace. This is deliberate and measured: the
 * trace of a throwable keeps the classes of its frames alive, the frames of a rejected put are those of the plugin that
 * is about to be unloaded, and an instance that a log or a result kept pinned that plugin's class loader (see
 * {@code StateNoPinTest}, which fails when the override of {@link #fillInStackTrace()} is removed).
 */
public final class StateRejectedException extends IllegalArgumentException {
    private static final int SHOWN = 40;

    private final String key;
    private final String path;
    private final String typeName;

    StateRejectedException(String key, String path, String typeName, String reason) {
        super("State value rejected: key '" + shorten(key) + "', path '" + path + "', type " + typeName
            + ": " + reason);
        this.key = shorten(key);
        this.path = String.valueOf(path);
        this.typeName = typeName;
    }

    /**
     * The key the plugin gave, cut to 40 characters.
     */
    public String key() {
        return key;
    }

    /**
     * Where in the value it went wrong, never cut: the key (at most 40 characters), then {@code [index]} for list and set elements and {@code {key}} for
     * map entries.
     */
    public String path() {
        return path;
    }

    /**
     * Class name of the offending object, {@code null} for a missing value.
     */
    public String typeName() {
        return typeName;
    }

    @Override
    public Throwable fillInStackTrace() {
        return this;
    }

    static String shorten(String text) {
        if (text == null) return "null";
        return text.length() <= SHOWN ? text : text.substring(0, SHOWN) + "...";
    }
}
