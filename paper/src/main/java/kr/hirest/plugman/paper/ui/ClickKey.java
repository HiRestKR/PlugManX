package kr.hirest.plugman.paper.ui;

import net.kyori.adventure.key.Key;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The identifier of a button: {@code plugmanx:ui/<serial>/<index>}. It comes back from the client and may be anything.
 * Any thread.
 */
record ClickKey(long serial, int index) {
    static final String NAMESPACE = "plugmanx";
    private static final Pattern VALUE = Pattern.compile("ui/(\\d{1,18})/(\\d{1,3})");

    static Key of(long serial, int index) {
        return Key.key(NAMESPACE, "ui/" + serial + "/" + index);
    }

    /** Empty for a key that no button has. */
    static Optional<ClickKey> parse(Key key) {
        if (!key.namespace().equals(NAMESPACE)) return Optional.empty();
        var matcher = VALUE.matcher(key.value());
        return matcher.matches() ? Optional.of(new ClickKey(Long.parseLong(matcher.group(1)), Integer.parseInt(matcher.group(2)))) : Optional.empty();
    }
}
