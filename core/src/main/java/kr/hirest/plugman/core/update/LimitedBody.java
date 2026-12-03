package kr.hirest.plugman.core.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * Collects an answer as UTF-8 text, but only up to a limit of bytes counted as they arrive (not the announced
 * length): past it the request is cancelled and the body fails with an {@link IOException}.
 */
final class LimitedBody implements HttpResponse.BodySubscriber<String> {
    private final long limit;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final CompletableFuture<String> body = new CompletableFuture<>();
    private Flow.Subscription subscription;
    private boolean done;

    LimitedBody(long limit) {
        this.limit = limit;
    }

    @Override
    public CompletionStage<String> getBody() {
        return body;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
        if (done) return;
        for (var buffer : buffers) {
            if (bytes.size() + (long) buffer.remaining() > limit) {
                done = true;
                subscription.cancel();
                body.completeExceptionally(new IOException("answer too large: more than " + limit + " bytes"));
                return;
            }
            var chunk = new byte[buffer.remaining()];
            buffer.get(chunk);
            bytes.writeBytes(chunk);
        }
    }

    @Override
    public void onError(Throwable problem) {
        done = true;
        body.completeExceptionally(problem);
    }

    @Override
    public void onComplete() {
        if (done) return;
        done = true;
        body.complete(bytes.toString(StandardCharsets.UTF_8));
    }
}
