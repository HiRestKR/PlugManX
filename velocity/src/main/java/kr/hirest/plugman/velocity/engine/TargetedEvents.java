package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.plugin.PluginContainer;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.internals.EventHandles;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sends an event to the handlers of one plugin, in the proxy's order, through the proxy's own dispatch. The proxy swallows
 * what a handler throws, so each handler is wrapped: the first Throwable of the handler, of its task or of its continuation
 * is kept as a text copy and passed on. The dispatch always starts on the plugin's executor, also for a handler that is not
 * asynchronous, so a handler that never returns holds one of the plugin's threads and never the caller. Engine thread.
 */
final class TargetedEvents {
    /** One dispatch. Holds no handler and no container. Any thread. */
    static final class Delivery {
        private final CompletableFuture<Object> end = new CompletableFuture<>();
        private final AtomicReference<PlainCause> failure = new AtomicReference<>();

        /** Completes normally when the last handler is done, whether one failed or not. */
        CompletableFuture<?> end() {
            return end;
        }

        /** The first Throwable so far. */
        Optional<PlainCause> failure() {
            return Optional.ofNullable(failure.get());
        }

        private void failed(Throwable thrown) {
            failure.compareAndSet(null, PlainCause.of(thrown));
        }

        /** @return whether all handlers were done in time; an interrupt ends the wait and stays set */
        boolean await(Duration timeout) {
            try {
                end.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
                return true;
            } catch (TimeoutException running) {
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return end.isDone();
            } catch (ExecutionException e) {
                failed(e.getCause());
                return true;
            }
        }
    }

    private final EventHandles events;
    private final EventManager manager;
    private final Tasks tasks;

    TargetedEvents(EventHandles events, EventManager manager, Tasks tasks) {
        this.events = Objects.requireNonNull(events, "events");
        this.manager = Objects.requireNonNull(manager, "manager");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
    }

    /** The plugin's handlers of an event class, its supertypes included, in the order they run. A new array. */
    Object[] handlers(Class<?> eventType, PluginContainer container) {
        var cache = events.bakeHandlers(manager, eventType);
        if (cache == null) return events.newRegistrations();
        var own = new ArrayList<>();
        for (var registration : events.handlers(cache)) {
            if (events.plugin(registration) == container) own.add(registration);
        }
        return events.newRegistrations(own.toArray());
    }

    /** Starts the dispatch and returns at once. */
    Delivery start(Object event, Object[] handlers, PluginContainer container) {
        var delivery = new Delivery();
        if (handlers.length == 0) {
            delivery.end.complete(event);
            return delivery;
        }
        var wrapped = new Object[handlers.length];
        for (var i = 0; i < handlers.length; i++) {
            var registration = handlers[i];
            wrapped[i] = events.newRegistration(container, events.order(registration), events.eventType(registration),
                events.instance(registration), new Recorder(handler(registration), delivery), events.asyncType(registration));
        }
        var array = events.newRegistrations(wrapped);
        Runnable dispatch = () -> {
            try {
                events.fire(manager, delivery.end, event, 0, true, array);
            } catch (Throwable thrown) {
                delivery.failed(thrown);
                delivery.end.complete(event);
            }
        };
        try {
            container.getExecutorService().execute(dispatch);
        } catch (RejectedExecutionException closedByThePlugin) {
            tasks.async(dispatch);
        }
        return delivery;
    }

    @SuppressWarnings("unchecked")
    private EventHandler<Object> handler(Object registration) {
        return (EventHandler<Object>) events.handler(registration);
    }

    private record Recorder(EventHandler<Object> handler, Delivery delivery) implements EventHandler<Object> {
        @Override
        public void execute(Object event) {
            try {
                handler.execute(event);
            } catch (Throwable thrown) {
                delivery.failed(thrown);
                throw thrown;
            }
        }

        @Override
        public EventTask executeAsync(Object event) {
            try {
                var task = handler.executeAsync(event);
                return task == null ? null : new RecordedTask(task, delivery);
            } catch (Throwable thrown) {
                delivery.failed(thrown);
                throw thrown;
            }
        }
    }

    private record RecordedTask(EventTask task, Delivery delivery) implements EventTask {
        @Override
        public boolean requiresAsync() {
            return task.requiresAsync();
        }

        @Override
        public void execute(Continuation continuation) {
            try {
                task.execute(new RecordedContinuation(continuation, delivery));
            } catch (Throwable thrown) {
                delivery.failed(thrown);
                throw thrown;
            }
        }
    }

    private record RecordedContinuation(Continuation continuation, Delivery delivery) implements Continuation {
        @Override
        public void resume() {
            continuation.resume();
        }

        @Override
        public void resumeWithException(Throwable thrown) {
            if (thrown != null) delivery.failed(thrown);
            continuation.resumeWithException(thrown);
        }
    }
}
