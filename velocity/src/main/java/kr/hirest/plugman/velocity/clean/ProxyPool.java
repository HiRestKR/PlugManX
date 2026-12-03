package kr.hirest.plugman.velocity.clean;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The executor that the container of a dead plugin hands out: work runs on the proxy's own pool, but whoever holds this
 * object can never end that pool. {@code shutdown}, {@code shutdownNow} and {@code close} only note that the holder asked;
 * after that the wrapper reports itself as shut down and terminated at once (the proxy's own stop calls {@code shutdown()} and
 * {@code awaitTermination(10 s)} on the pool of every registered container and must not wait), before that
 * {@code awaitTermination} waits for the time given and says no. Work is accepted and run on the proxy's pool all the time:
 * the stale registrations of a dead plugin still hop through its container. The proxy's pool serves
 * commands without a registrant and the handlers of neutralised registrations, so a shutdown handler that ends "its"
 * pool as its last line would otherwise break player commands for the rest of the proxy's life.
 */
final class ProxyPool extends AbstractExecutorService {
    private final ExecutorService proxy;
    private volatile boolean asked;

    ProxyPool(ExecutorService proxy) {
        this.proxy = Objects.requireNonNull(proxy, "proxy");
    }

    @Override
    public void execute(Runnable command) {
        proxy.execute(command);
    }

    @Override
    public void shutdown() {
        asked = true;
    }

    @Override
    public List<Runnable> shutdownNow() {
        asked = true;
        return List.of();
    }

    @Override
    public boolean isShutdown() {
        return asked;
    }

    @Override
    public boolean isTerminated() {
        return asked;
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        if (asked) return true;
        unit.sleep(timeout);
        return asked;
    }

    @Override
    public void close() {
        asked = true;
    }
}
