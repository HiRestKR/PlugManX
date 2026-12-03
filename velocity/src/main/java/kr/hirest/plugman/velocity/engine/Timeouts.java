package kr.hirest.plugman.velocity.engine;

import java.time.Duration;
import java.util.List;

/**
 * How long the engine thread waits for plugin code, and how long after an unload the caches are cleaned once more. A wait
 * that ends is never a failure by itself (06-amendments B11).
 *
 * @param construct   the constructor; the wait is repeated and reported each time, because nothing can go on without it
 * @param init        the plugin's {@code ProxyInitializeEvent} handlers
 * @param redeliver   all events of one kind that are delivered again after a load, together
 * @param preShutdown the plugin's {@code ProxyPreShutdownEvent} handlers
 * @param shutdown    the plugin's {@code ProxyShutdownEvent} handlers
 * @param latePass    the delay of the second cache and permission pass
 * @param askAgain    how long after a load players who were in the middle of their login are asked for
 */
record Timeouts(Duration construct, Duration init, Duration redeliver, Duration preShutdown, Duration shutdown, Duration latePass,
                List<Duration> askAgain) {
    static Timeouts standard() {
        return new Timeouts(Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofSeconds(10), Duration.ofSeconds(10),
            Duration.ofSeconds(30), Duration.ofSeconds(5), List.of(Duration.ofSeconds(5), Duration.ofSeconds(30)));
    }
}
