package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.plugin.PluginContainer;
import kr.hirest.plugman.velocity.internals.EventHandles;
import kr.hirest.plugman.velocity.platform.LoginEvents;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;

/**
 * Whether a running plugin has a handler of a login event that can suspend the login (06-amendments B7): a listener method
 * that takes a continuation or returns a task, or a functional handler that returns tasks. Reads the methods the proxy has
 * read already when the listener was registered. What cannot be read counts as yes. Engine thread.
 */
final class LoginPath {
    private static final int TRIES = 5;

    private LoginPath() {
    }

    static boolean in(EventHandles events, EventManager manager, PluginContainer container) {
        for (var registration : registrations(events, manager)) {
            if (events.plugin(registration) != container) continue;
            var type = events.eventType(registration);
            if (!LoginEvents.NAMES.contains(type.getSimpleName())) continue;
            try {
                var listener = events.instance(registration);
                var functional = listener == null || listener instanceof EventHandler<?>;
                if (functional ? returnsTasks(events.handler(registration)) : suspends(listener, type)) return true;
            } catch (NoSuchMethodException | LinkageError unreadable) {
                return true;
            }
        }
        return false;
    }

    private static boolean returnsTasks(Object handler) throws NoSuchMethodException {
        return handler.getClass().getMethod("executeAsync", Object.class).getDeclaringClass() != EventHandler.class;
    }

    private static boolean suspends(Object listener, Class<?> event) {
        for (Class<?> type = listener.getClass(); type != null; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(Subscribe.class) || method.getParameterCount() == 0 || method.getParameterTypes()[0] != event) continue;
                if (method.getParameterCount() > 1 || EventTask.class.isAssignableFrom(method.getReturnType())) return true;
            }
        }
        return false;
    }

    /** A copy; the proxy changes the table under a lock of its own, so a copy that meets a change is taken again. */
    private static List<Object> registrations(EventHandles events, EventManager manager) {
        for (var attempt = 1; ; attempt++) {
            try {
                return new ArrayList<>(events.handlersByType(manager).values());
            } catch (ConcurrentModificationException changing) {
                if (attempt == TRIES) throw changing;
            }
        }
    }
}
