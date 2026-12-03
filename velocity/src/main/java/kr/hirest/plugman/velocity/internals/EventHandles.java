package kr.hirest.plugman.velocity.internals;

import com.github.benmanes.caffeine.cache.LoadingCache;
import com.google.common.collect.ListMultimap;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.plugin.PluginContainer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The event manager of the proxy: handler registrations, the caches that hold listener classes, the arrays that
 * in-flight events hold, and the private {@code fire}. A registration or a handler cache is an {@code Object} here
 * because its class is not public. Thread: the engine thread; the arrays are shared with event threads, so an element is
 * replaced only with {@link #replaceHandler}.
 */
public final class EventHandles {
    private static final String MANAGER = Handles.P + "event.VelocityEventManager";
    private static final String CACHE = MANAGER + "$HandlersCache";
    private static final String REGISTRATION = MANAGER + "$HandlerRegistration";
    private static final String TRACKER = Handles.P + "event.EventTypeTracker";
    private static final String ADAPTER = Handles.P + "event.CustomHandlerAdapter";

    private final Class<?> registrationType;
    private final VarHandle elements;
    private final MethodHandle registerInternally;
    private final MethodHandle fire;
    private final MethodHandle bake;
    private final VarHandle byType;
    private final VarHandle cache;
    private final VarHandle untargeted;
    private final VarHandle tracker;
    private final VarHandle handlers;
    private final MethodHandle newRegistration;
    private final VarHandle plugin;
    private final VarHandle order;
    private final VarHandle eventType;
    private final VarHandle handler;
    private final VarHandle asyncType;
    private final VarHandle instance;
    private final VarHandle friends;
    private final VarHandle adapters;
    private final MethodHandle setAdapters;
    private final VarHandle adapterFilter;
    private final VarHandle adapterValidator;
    private final VarHandle adapterBuilder;

    EventHandles(Handles h) {
        registrationType = h.type(REGISTRATION);
        elements = MethodHandles.arrayElementVarHandle(registrationType.arrayType());
        registerInternally = h.method(MANAGER, "registerInternally", true, "PluginContainer", "Object");
        fire = h.method(MANAGER, "fire", true, "CompletableFuture", "Object", "int", "boolean", "HandlerRegistration[]");
        bake = h.method(MANAGER, "bakeHandlers", true, "Class");
        byType = h.field(MANAGER, "handlersByType", true);
        cache = h.field(MANAGER, "handlersCache", true);
        untargeted = h.field(MANAGER, "untargetedMethodHandlers", true);
        tracker = h.field(MANAGER, "eventTypeTracker", true);
        handlers = h.field(CACHE, "handlers", true);
        newRegistration = h.constructor(REGISTRATION, true, "PluginContainer", "short", "Class", "Object", "EventHandler", "AsyncType");
        plugin = h.field(REGISTRATION, "plugin", true);
        order = h.field(REGISTRATION, "order", true);
        eventType = h.field(REGISTRATION, "eventType", true);
        handler = h.field(REGISTRATION, "handler", true);
        asyncType = h.field(REGISTRATION, "asyncType", true);
        instance = h.field(REGISTRATION, "instance", true);
        friends = h.field(TRACKER, "friends", true);
        adapters = h.field(MANAGER, "handlerAdapters", false);
        setAdapters = h.setter(MANAGER, "handlerAdapters", false);
        adapterFilter = h.field(ADAPTER, "filter", false);
        adapterValidator = h.field(ADAPTER, "validator", false);
        adapterBuilder = h.field(ADAPTER, "handlerBuilder", false);
    }

    // ---- manager ----

    /** Registers the {@code @Subscribe} methods of {@code listener} for {@code container}. */
    public void registerInternally(EventManager manager, PluginContainer container, Object listener) {
        Handles.call(registerInternally, manager, container, listener);
    }

    /**
     * Runs {@code event} through {@code registrations} from {@code index} on, each handler on its plugin's executor. The
     * proxy swallows handler exceptions here, so a caller that needs them wraps the registrations.
     *
     * @param registrations an array made by {@link #newRegistrations}, or a {@link #handlers} array
     */
    public void fire(EventManager manager, CompletableFuture<?> future, Object event, int index, boolean currentlyAsync,
                     Object[] registrations) {
        Handles.call(fire, manager, future, event, index, currentlyAsync, registrations);
    }

    /** The sorted handler cache of an event class, including handlers of its supertypes. */
    public Object bakeHandlers(EventManager manager, Class<?> eventClass) {
        return Handles.call(bake, manager, eventClass);
    }

    /** The registrations of a handler cache: the same array object that in-flight events hold. */
    public Object[] handlers(Object handlerCache) {
        return (Object[]) handlers.get(handlerCache);
    }

    /** Registrations of listener methods by event class, live. */
    @SuppressWarnings("unchecked")
    public ListMultimap<Class<?>, Object> handlersByType(EventManager manager) {
        return (ListMultimap<Class<?>, Object>) byType.get(manager);
    }

    /** Handler caches by event class, live; the caches hold their registrations strongly. */
    @SuppressWarnings("unchecked")
    public LoadingCache<Class<?>, Object> handlersCache(EventManager manager) {
        return (LoadingCache<Class<?>, Object>) cache.get(manager);
    }

    /** Method handles of listener methods by method, live; keys hold the listener classes strongly. */
    @SuppressWarnings("unchecked")
    public LoadingCache<Object, Object> untargetedMethodHandlers(EventManager manager) {
        return (LoadingCache<Object, Object>) untargeted.get(manager);
    }

    public Object eventTypeTracker(EventManager manager) {
        return tracker.get(manager);
    }

    /** Event classes that other event classes share handlers with, live. */
    @SuppressWarnings("unchecked")
    public ConcurrentMap<Class<?>, Object> friends(Object eventTypeTracker) {
        return (ConcurrentMap<Class<?>, Object>) friends.get(eventTypeTracker);
    }

    // ---- registrations ----

    /** Replaces one element of a registration array; the write is visible to the threads that run the event. */
    public void replaceHandler(Object[] registrations, int index, Object registration) {
        elements.setRelease(registrations, index, registration);
    }

    /** A new array of registrations, of the array type that {@link #fire} needs. */
    public Object[] newRegistrations(Object... registrations) {
        return (Object[]) Handles.array(registrationType, registrations);
    }

    /**
     * @param handler   a {@code com.velocitypowered.api.event.EventHandler}
     * @param asyncType the proxy's {@code AsyncType} constant
     */
    public Object newRegistration(PluginContainer container, short order, Class<?> eventType, Object instance, Object handler,
                                  Object asyncType) {
        return Handles.call(newRegistration, container, order, eventType, instance, handler, asyncType);
    }

    public PluginContainer plugin(Object registration) {
        return (PluginContainer) plugin.get(registration);
    }

    public short order(Object registration) {
        return (short) order.get(registration);
    }

    public Class<?> eventType(Object registration) {
        return (Class<?>) eventType.get(registration);
    }

    /** The {@code EventHandler} of a registration. */
    public Object handler(Object registration) {
        return handler.get(registration);
    }

    public Object asyncType(Object registration) {
        return asyncType.get(registration);
    }

    /** The listener object, or null for a functional handler. */
    public Object instance(Object registration) {
        return instance.get(registration);
    }

    // ---- handler adapters (optional) ----

    /** The adapters added by plugins (Kotlin support, for one), live. */
    @SuppressWarnings("unchecked")
    public List<Object> handlerAdapters(EventManager manager) {
        return (List<Object>) Handles.need(adapters, MANAGER + "#handlerAdapters").get(manager);
    }

    /** @throws MissingInternalException the proxy has no writer for this field */
    public void setHandlerAdapters(EventManager manager, List<Object> value) {
        Handles.call(Handles.need(setAdapters, MANAGER + "#handlerAdapters="), manager, value);
    }

    @SuppressWarnings("unchecked")
    public Predicate<Object> adapterFilter(Object adapter) {
        return (Predicate<Object>) Handles.need(adapterFilter, ADAPTER + "#filter").get(adapter);
    }

    @SuppressWarnings("unchecked")
    public BiConsumer<Object, Object> adapterValidator(Object adapter) {
        return (BiConsumer<Object, Object>) Handles.need(adapterValidator, ADAPTER + "#validator").get(adapter);
    }

    @SuppressWarnings("unchecked")
    public Function<Object, Object> adapterBuilder(Object adapter) {
        return (Function<Object, Object>) Handles.need(adapterBuilder, ADAPTER + "#handlerBuilder").get(adapter);
    }
}
