package kr.hirest.plugman.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Properties;

/**
 * Facts about this build that every platform shares.
 */
public final class PlugManCore {
    /** The PlugManX version, written into the jar by the build. */
    public static final String VERSION = readVersion();

    private PlugManCore() {
    }

    private static String readVersion() {
        var properties = new Properties();
        try (var in = PlugManCore.class.getResourceAsStream("version.properties")) {
            if (in == null) throw new IllegalStateException("version.properties is missing from the PlugManX jar");
            properties.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var version = properties.getProperty("version");
        if (version == null) throw new IllegalStateException("version.properties has no version");
        return version;
    }
}
