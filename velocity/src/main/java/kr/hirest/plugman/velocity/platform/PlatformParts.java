package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * The parts of the platform that need the proxy's internals.
 *
 * @param listener an event listener that the parts need; PlugManX registers it as its own
 */
public record PlatformParts(Engine engine, Linkage linkage, LeakProbe leakProbe, Optional<Object> listener) {
    public PlatformParts {
        Objects.requireNonNull(engine, "engine");
        Objects.requireNonNull(linkage, "linkage");
        Objects.requireNonNull(leakProbe, "leakProbe");
        Objects.requireNonNull(listener, "listener");
    }

    /**
     * The parts of a proxy whose self-check failed: the planner refuses everything before it asks the engine, which would
     * refuse too. Links no internals.
     */
    public static PlatformParts closed(List<String> missing, Function<Reason, String> text) {
        Linkage linkage = (target, jar, candidates) -> CompletableFuture.completedFuture(new LinkReport(Map.of(), List.of()));
        return new PlatformParts(new ClosedEngine(() -> text.apply(Reason.of(MessageKey.ERROR_SELF_CHECK, String.join(", ", missing)))), linkage, new NoProbe(), Optional.empty());
    }

    private static final class NoProbe implements LeakProbe {
        @Override
        public List<Holder> cheap(UnloadTicket t) {
            return List.of();
        }

        @Override
        public CompletableFuture<List<Holder>> deep(UnloadTicket t, Duration limit) {
            return CompletableFuture.completedFuture(List.of());
        }
    }
}
