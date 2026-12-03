package kr.hirest.plugman.paper.leak;

import javax.management.InstanceNotFoundException;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/**
 * Registrations that live in the JVM and not in the server: Log4j appenders, JUL handlers, JMX beans. JDBC drivers are not
 * looked at: {@code DriverManager.getDrivers()} would run a service loader and initialise classes through our own loader on
 * the main thread, and it shows an unloaded plugin's driver to nobody. The text of the deep walk names them as a blind
 * spot instead.
 */
final class JvmChecks {
    private JvmChecks() {
    }

    static void appenders(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var appender : view.appenders()) {
            if (scan.over(round++)) return;
            if (owned.ownsObject(appender)) scan.add(HolderText.APPENDER, Names.of(appender), Names.of(appender));
        }
    }

    static void julHandlers(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var handler : view.julHandlers()) {
            if (scan.over(round++)) return;
            if (owned.ownsObject(handler)) scan.add(HolderText.JUL_HANDLER, Names.of(handler));
        }
    }

    static void mbeans(ServerView view, LoaderSet owned, Scan scan) {
        var server = view.mbeans();
        var round = 0;
        for (var name : server.queryNames(null, null)) {
            if (scan.over(round++)) return;
            if (owned.owns(loaderOf(server, name))) scan.add(HolderText.JMX_BEAN, Masking.safe(name.getCanonicalName()));
        }
    }

    private static ClassLoader loaderOf(MBeanServer server, ObjectName name) {
        try {
            return server.getClassLoaderFor(name);
        } catch (InstanceNotFoundException gone) {
            return null;
        }
    }
}
