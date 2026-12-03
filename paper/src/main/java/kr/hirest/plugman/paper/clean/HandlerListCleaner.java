package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.ClassLoaderInternals;
import kr.hirest.plugman.paper.check.MiscInternals;
import kr.hirest.plugman.paper.engine.TargetRef;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Handler lists of the target's own event classes (design steps 3 and 11, 06 A27). {@link #collect()} must run before
 * the loaders are closed: it asks each plugin loader of the target for the classes of the given names that it already
 * holds, and keeps the {@code HandlerList} of every loaded {@code Event} subtype that declares a static
 * {@code getHandlerList}. {@link #remove()} runs after the disable and takes the collected lists out of the server's
 * table of all handler lists. Library loaders cannot be asked and are skipped.
 *
 * <p>A list is the target's only when a static field of a class that the target's loaders defined holds exactly that
 * object, and no class outside the target in the event's hierarchy returns the same object from its own
 * {@code getHandlerList}. An event that merely hands out the list of a server event, or keeps it in a field of its own,
 * owns nothing. Reading the field initialises a class that is loaded but was never initialised; the JDK offers no way
 * to ask first, and the design accepts it for the target's own event classes.
 *
 * <p>The names are the candidates: the engine passes the target's jar class names (no library names), best already
 * narrowed to classes that may be events by the class index, which is built off the main thread. Main thread; the two
 * steps share the collected lists, so use one cleaner object per unload.
 */
public final class HandlerListCleaner {
    private final Supplier<ArrayList<HandlerList>> table;
    private final Predicate<ClassLoader> canAsk;
    private final BiFunction<ClassLoader, String, Class<?>> ask;
    private final Supplier<? extends Collection<String>> names;
    private final List<HandlerList> collected = new ArrayList<>();

    /**
     * @param names candidate class names of the target's own jar
     */
    public HandlerListCleaner(MiscInternals misc, ClassLoaderInternals loaders, Supplier<? extends Collection<String>> names) {
        this(misc, LoadedClasses.of(loaders), names);
    }

    HandlerListCleaner(MiscInternals misc, LoadedClasses loaded, Supplier<? extends Collection<String>> names) {
        this(misc::handlerLists, loaded::canAsk, loaded::find, names);
    }

    HandlerListCleaner(Supplier<ArrayList<HandlerList>> table, Predicate<ClassLoader> canAsk,
                       BiFunction<ClassLoader, String, Class<?>> ask, Supplier<? extends Collection<String>> names) {
        this.table = Objects.requireNonNull(table, "table");
        this.canAsk = Objects.requireNonNull(canAsk, "canAsk");
        this.ask = Objects.requireNonNull(ask, "ask");
        this.names = Objects.requireNonNull(names, "names");
    }

    /** The step that keeps the lists, before the plugin is disabled. */
    public CleanStep collect() {
        return new Collect();
    }

    /** The step that removes the kept lists from the server's table, after the disable. */
    public CleanStep remove() {
        return new Remove();
    }

    private final class Collect implements CleanStep {
        @Override
        public String name() {
            return "event-classes";
        }

        @Override
        public void run(CleanRun run) {
            var target = run.target();
            var failures = new Failures();
            for (var name : names.get()) {
                for (var loader : target.loaders()) {
                    failures.attempt(() -> {
                        if (!canAsk.test(loader)) return;
                        var type = ask.apply(loader, name);
                        if (type != null && target.ownsClass(type) && Event.class.isAssignableFrom(type)) keep(target, type);
                    });
                }
            }
            failures.rethrow();
        }
    }

    private final class Remove implements CleanStep {
        @Override
        public String name() {
            return "handler-lists";
        }

        @Override
        public void run(CleanRun run) {
            var all = table.get();
            int removed;
            synchronized (all) {
                var before = all.size();
                all.removeIf(list -> contains(collected, list));
                removed = before - all.size();
            }
            collected.clear();
            run.count(MessageKey.CLEAN_HANDLER_LISTS, removed);
        }
    }

    private void keep(TargetRef target, Class<?> type) throws ReflectiveOperationException {
        if (!declaresAccessor(type)) return;
        var held = new ArrayList<HandlerList>();
        for (Class<?> c = type; c != null && target.ownsClass(c); c = c.getSuperclass()) {
            for (var field : c.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) || field.getType() != HandlerList.class) continue;
                field.setAccessible(true);
                var value = (HandlerList) field.get(null);
                if (value != null && !contains(held, value)) held.add(value);
            }
        }
        var foreign = new ArrayList<HandlerList>();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            if (target.ownsClass(c) || !declaresAccessor(c)) continue;
            var accessor = c.getDeclaredMethod("getHandlerList");
            accessor.setAccessible(true);
            foreign.add((HandlerList) accessor.invoke(null));
        }
        for (var list : held) if (!contains(foreign, list) && !contains(collected, list)) collected.add(list);
    }

    private static boolean declaresAccessor(Class<?> type) {
        try {
            var method = type.getDeclaredMethod("getHandlerList");
            return Modifier.isStatic(method.getModifiers()) && method.getReturnType() == HandlerList.class;
        } catch (NoSuchMethodException none) {
            return false;
        }
    }

    private static boolean contains(List<HandlerList> lists, HandlerList wanted) {
        for (var list : lists) if (list == wanted) return true;
        return false;
    }
}
