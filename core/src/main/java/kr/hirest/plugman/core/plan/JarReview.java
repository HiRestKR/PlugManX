package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.InvalidPluginException;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.Platform;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import static kr.hirest.plugman.core.model.Reason.of;

/**
 * Looks at the jar of one plan member: hashes it and asks the inspector, both on async tasks. Hashes are cached by the file
 * stamp, inspections by the hash, and only those without a running plugin: the others depend on the live server.
 */
final class JarReview {
    /**
     * Everything the planner learns about one member's jar.
     *
     * @param file    the chosen file; empty when there is none or it is no good
     * @param refusal why the jar cannot be used
     * @param sha256  content hash of the chosen file, empty when there is no file
     */
    record Review(PluginId id, Optional<JarFileInfo> file, Optional<Reason> refusal, FindingRules.Applied applied, String sha256) {
        static Review refused(PluginId id, Reason reason) {
            return new Review(id, Optional.empty(), Optional.of(reason), FindingRules.Applied.NONE, "");
        }

        Optional<JarDescriptor> descriptor() {
            return file.flatMap(JarFileInfo::descriptor);
        }
    }

    /**
     * What the review needs from the server.
     */
    record Services(Platform platform, PluginFiles files, StoredJars stored, DependentsClosure closure,
                    Lru<String, String> hashes, Lru<String, List<FeatureFinding>> inspections) {
        <T> CompletableFuture<T> async(Callable<T> work) {
            var future = new CompletableFuture<T>();
            try {
                platform.tasks().async(() -> {
                    try {
                        future.complete(work.call());
                    } catch (Throwable t) {
                        future.completeExceptionally(t);
                    }
                });
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
            return future;
        }
    }

    private JarReview() {
    }

    /**
     * A jar that will be loaded: the file that {@link PluginFiles} chose.
     */
    static CompletableFuture<Review> ofChoice(Services s, Op op, OpOptions o, PluginId id, Optional<PluginInfo> running, Choice choice) {
        return switch (choice) {
            case Choice.Refused r -> CompletableFuture.completedFuture(Review.refused(id, r.reason()));
            case Choice.Invalid i ->
                CompletableFuture.completedFuture(Review.refused(id, of(MessageKey.REFUSED_JAR_INVALID, i.file().fileName(), i.problem())));
            case Choice.Found f -> s.async(() -> inspect(s, op, o, id, running, f.file()));
        };
    }

    /**
     * A running plugin that will be unloaded: only what the inspector says, which needs no readable jar for that (K24). An
     * inspector that throws hides findings that may forbid the unload, so it is a refusal, and with --force a risk line.
     */
    static CompletableFuture<Review> ofRunning(Services s, Op op, OpOptions o, PluginInfo running) {
        return s.async(() -> {
            try {
                var found = s.platform().inspector().inspect(running.jar(), op, Optional.of(running));
                return new Review(running.id(), Optional.empty(), Optional.empty(), FindingRules.apply(running.id(), found, o), "");
            } catch (Throwable t) {
                var reason = PlanReasons.internal(t);
                if (!o.force()) return Review.refused(running.id(), reason);
                return new Review(running.id(), Optional.empty(), Optional.empty(),
                    new FindingRules.Applied(List.of(), Optional.empty(), List.of(reason)), "");
            }
        });
    }

    private static Review inspect(Services s, Op op, OpOptions o, PluginId id, Optional<PluginInfo> running, JarFileInfo file) {
        try {
            var stamp = file.path() + "|" + file.size() + "|" + file.modified();
            var sha = s.hashes().get(stamp);
            if (sha == null) {
                sha = Hashes.sha256(file.path());
                s.hashes().put(stamp, sha);
            }
            var key = sha + "|" + op;
            var found = running.isEmpty() ? s.inspections().get(key) : null;
            if (found == null) {
                found = s.platform().inspector().inspect(file.path(), op, running);
                if (running.isEmpty()) s.inspections().put(key, found);
            }
            return new Review(id, Optional.of(file), Optional.empty(), FindingRules.apply(id, found, o), sha);
        } catch (InvalidPluginException e) {
            return Review.refused(id, of(MessageKey.REFUSED_JAR_INVALID, file.fileName(), of(MessageKey.REASON_BAD_DESCRIPTOR, e.getMessage())));
        } catch (IOException e) {
            return Review.refused(id, of(MessageKey.REFUSED_JAR_INVALID, file.fileName(), of(MessageKey.REASON_UNREADABLE)));
        }
    }
}
