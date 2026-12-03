package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;

/** The {@code what} of a {@code CleanCount}: the part of a {@code clean.*} key after the section. */
final class Counts {
    private static final String SECTION = "clean.";

    private Counts() {
    }

    static String what(MessageKey key) {
        var path = key.path();
        if (!path.startsWith(SECTION)) throw new IllegalArgumentException(path + " is not a clean.* key");
        return path.substring(SECTION.length());
    }
}
