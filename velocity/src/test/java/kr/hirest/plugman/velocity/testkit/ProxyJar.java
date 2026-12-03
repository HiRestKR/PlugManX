package kr.hirest.plugman.velocity.testkit;

import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;
import org.junit.jupiter.api.Assumptions;

import java.lang.reflect.Constructor;

/**
 * The real proxy classes of a Velocity 4.3 jar, which is not a dependency of the build: the jar is on the test class path
 * only when Gradle is given {@code -PvelocityProxyJar=<path>}. Tests that need it call {@link #require()} and are
 * skipped without it.
 */
public final class ProxyJar {
    public static final String P = "com.velocitypowered.proxy.";

    private ProxyJar() {
    }

    public static ClassLoader loader() {
        return ProxyJar.class.getClassLoader();
    }

    public static boolean available() {
        try {
            Class.forName(P + "plugin.VelocityPluginManager", false, loader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Skips the calling test or class when the proxy jar is not on the class path. */
    public static void require() {
        Assumptions.assumeTrue(available(), "velocityProxyJar is not set: the proxy classes are not available");
    }

    public static Class<?> type(String relativeName) throws ClassNotFoundException {
        return Class.forName(P + relativeName, false, loader());
    }

    /** A real {@code VelocityPluginManager}; its server is an instance made without a constructor, which it never uses here. */
    public static PluginManager pluginManager() throws ReflectiveOperationException {
        var server = type("VelocityServer");
        var unsafeClass = Class.forName("sun.misc.Unsafe");
        var field = unsafeClass.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var fake = unsafeClass.getMethod("allocateInstance", Class.class).invoke(field.get(null), server);
        Constructor<?> constructor = type("plugin.VelocityPluginManager").getConstructor(server);
        return (PluginManager) constructor.newInstance(fake);
    }

    /** A real {@code VelocityChannelRegistrar}. */
    public static ChannelRegistrar registrar() throws ReflectiveOperationException {
        return (ChannelRegistrar) type("util.VelocityChannelRegistrar").getConstructor().newInstance();
    }
}
