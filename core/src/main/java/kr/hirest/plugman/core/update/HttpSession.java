package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The requests of one update check. The client is made at the first request and closed at the end, so nothing stays
 * open between two checks. Blocking: it belongs on an async task.
 *
 * <p>A 429 answer is waited out once per request, for the seconds of {@code Retry-After} (seconds or a date), else
 * of {@code X-Ratelimit-Reset}, else 10 s, at least 1 s. All waits of the session share one budget of 60 s: a wait
 * is cut to what is left, and with nothing left a 429 is a failure at once. A second 429 for one request is a failure
 * too. An answer may be 8 MB at most. {@link #cancel} ends a running wait or request at once and stops every later one.
 */
final class HttpSession implements AutoCloseable {
    static final Duration DEFAULT_WAIT = Duration.ofSeconds(10);
    static final Duration MAX_WAIT = Duration.ofSeconds(60);
    static final long MAX_BODY_BYTES = 8L * 1024 * 1024;

    /**
     * How the wait after a 429 passes. Tests replace it so they need no real time.
     */
    @FunctionalInterface
    interface Pause {
        void pause(Duration time) throws InterruptedException;
    }

    record Response(int status, String body) {
    }

    private final HttpSettings settings;
    private final Supplier<HttpClient> clients;
    private final Consumer<Reason> progress;
    private final CountDownLatch cancelled = new CountDownLatch(1);
    private final Pause pause;
    private Duration budget = MAX_WAIT;
    private HttpClient client;

    /**
     * @param pause null for the real wait, which {@link #cancel} cuts short
     */
    HttpSession(HttpSettings settings, Supplier<HttpClient> clients, Pause pause, Consumer<Reason> progress) {
        this.settings = settings;
        this.clients = clients;
        this.progress = progress;
        this.pause = pause != null ? pause : time -> cancelled.await(time.toNanos(), TimeUnit.NANOSECONDS);
    }

    Response get(URI uri) throws CheckFailure {
        return send(request(uri).GET().header("Accept", "application/json").build());
    }

    Response post(URI uri, String json) throws CheckFailure {
        return send(request(uri).header("Content-Type", "application/json").header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build());
    }

    void cancel() {
        cancelled.countDown();
        synchronized (this) {
            if (client != null) client.shutdownNow();
        }
    }

    @Override
    public synchronized void close() {
        if (client == null) return;
        client.shutdownNow();
        client.close();
        client = null;
    }

    private HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(settings.timeout()).header("User-Agent", settings.userAgent());
    }

    private Response send(HttpRequest request) throws CheckFailure {
        for (var attempt = 0; ; attempt++) {
            var response = exchange(request);
            if (response.statusCode() != 429) return new Response(response.statusCode(), response.body());
            if (attempt > 0 || budget.isZero() || budget.isNegative()) throw CheckFailure.http(429);
            var wait = waitFor(response);
            if (wait.compareTo(budget) > 0) wait = budget;
            budget = budget.minus(wait);
            progress.accept(Reason.of(MessageKey.CHECK_RATE_LIMITED, Long.toString(wait.toSeconds())));
            try {
                pause.pause(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw CheckFailure.reason(MessageKey.CHECK_INTERRUPTED);
            }
        }
    }

    private HttpResponse<String> exchange(HttpRequest request) throws CheckFailure {
        if (cancelled.getCount() == 0) throw CheckFailure.reason(MessageKey.CHECK_CANCELLED);
        try {
            return client().send(request, info -> new LimitedBody(MAX_BODY_BYTES));
        } catch (HttpTimeoutException e) {
            throw CheckFailure.timeout();
        } catch (IOException e) {
            throw CheckFailure.text(e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw CheckFailure.reason(MessageKey.CHECK_INTERRUPTED);
        } catch (CheckFailure e) {
            throw e;
        } catch (Throwable problem) {
            throw CheckFailure.text(problem.toString());
        }
    }

    /**
     * Made at the first request. A cancel that comes before or while it is made stops the request: nothing goes out
     * after {@link #cancel} returned.
     */
    private synchronized HttpClient client() throws CheckFailure {
        if (cancelled.getCount() == 0) throw CheckFailure.reason(MessageKey.CHECK_CANCELLED);
        if (client == null) {
            var made = clients.get();
            if (cancelled.getCount() == 0) {
                made.shutdownNow();
                made.close();
                throw CheckFailure.reason(MessageKey.CHECK_CANCELLED);
            }
            client = made;
        }
        return client;
    }

    /**
     * Seconds from {@code Retry-After} (a number or an HTTP date), else {@code X-Ratelimit-Reset}; at least 1 and at
     * most 60; ten when neither is there or usable.
     */
    static Duration waitFor(HttpResponse<?> response) {
        var wait = header(response, "Retry-After").flatMap(HttpSession::retryAfter)
            .or(() -> header(response, "X-Ratelimit-Reset").flatMap(HttpSession::seconds)).orElse(DEFAULT_WAIT);
        return wait.compareTo(MAX_WAIT) > 0 ? MAX_WAIT : wait;
    }

    private static Optional<String> header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name);
    }

    private static Optional<Duration> seconds(String text) {
        try {
            return Optional.of(Duration.ofSeconds(Math.max(1, Long.parseLong(text.strip()))));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static Optional<Duration> retryAfter(String text) {
        var number = seconds(text);
        if (number.isPresent()) return number;
        try {
            var date = ZonedDateTime.parse(text.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return Optional.of(Duration.ofSeconds(Math.max(1, Duration.between(Instant.now(), date).toSeconds())));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }
}
