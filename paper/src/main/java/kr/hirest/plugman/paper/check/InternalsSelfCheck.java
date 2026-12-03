package kr.hirest.plugman.paper.check;

import kr.hirest.plugman.core.platform.SelfCheck;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Checks by name and signature that every {@link Member} exists in the running server, before any class that links
 * server internals is loaded. A class is loaded with {@code Class.forName(name, false, loader)}, so a missing class is
 * a message and not a {@link NoClassDefFoundError}, and no server class gets initialised: a static field is looked at
 * only, a handle is made for instance members only. Any thread (the live part: main thread).
 */
public final class InternalsSelfCheck {
    private static final MethodHandles.Lookup SELF = MethodHandles.lookup();

    private InternalsSelfCheck() {
    }

    /** The shipped list against {@code server}, plus {@link LiveChecks}. Main thread. */
    public static SelfCheck runLive(ClassLoader server, String verifiedAgainst) {
        var result = run(server, MemberList.standard(), verifiedAgainst);
        var live = LiveChecks.run(server);
        if (live.isEmpty()) return result;
        var required = new LinkedHashSet<>(result.missingRequired());
        required.addAll(live);
        return new SelfCheck(false, List.copyOf(required), result.missingOptional(), verifiedAgainst);
    }

    /** Offline part: members only. Ok when no required member has a problem. */
    public static SelfCheck run(ClassLoader server, List<Member> members, String verifiedAgainst) {
        Set<String> required = new LinkedHashSet<>();
        Set<String> optional = new LinkedHashSet<>();
        for (var member : members) {
            problem(server, member).ifPresent(text -> (member.required() ? required : optional).add(text));
        }
        return new SelfCheck(required.isEmpty(), List.copyOf(required), List.copyOf(optional), verifiedAgainst);
    }

    /** What is wrong with one member, empty when it is fine. */
    public static Optional<String> problem(ClassLoader server, Member member) {
        Class<?> owner;
        try {
            owner = Class.forName(member.owner(), false, server);
        } catch (ClassNotFoundException e) {
            return Optional.of(member.owner() + ": class missing");
        } catch (LinkageError e) {
            return Optional.of(member.owner() + ": class cannot be loaded (" + e + ")");
        }
        try {
            return switch (member.kind()) {
                case CLASS -> Optional.empty();
                case FIELD -> field(owner, member);
                case METHOD -> method(owner, member);
                case CONSTRUCTOR -> constructor(owner, member);
            };
        } catch (LinkageError | ReflectiveOperationException | RuntimeException e) {
            return Optional.of(member.key() + ": cannot be inspected (" + e + ")");
        }
    }

    private static Optional<String> field(Class<?> owner, Member m) throws ReflectiveOperationException {
        Field field;
        try {
            field = m.priv() ? owner.getDeclaredField(m.name()) : owner.getField(m.name());
        } catch (NoSuchFieldException e) {
            return Optional.of(m.key() + ": field missing");
        }
        var shape = shape(m, Modifier.isStatic(field.getModifiers()));
        if (shape != null) return Optional.of(shape);
        if (!field.getType().getSimpleName().equals(m.type())) {
            return Optional.of(m.key() + ": type is " + field.getType().getSimpleName() + ", expected " + m.type());
        }
        if (m.priv()) {
            var lookup = MethodHandles.privateLookupIn(owner, SELF);
            if (!m.isStatic()) lookup.unreflectVarHandle(field);
        }
        return Optional.empty();
    }

    private static Optional<String> method(Class<?> owner, Member m) throws ReflectiveOperationException {
        var named = Arrays.stream(m.priv() ? hierarchy(owner) : owner.getMethods())
            .filter(candidate -> candidate.getName().equals(m.name())).toList();
        if (named.isEmpty()) return Optional.of(m.key() + ": method missing");
        if (m.params().equals(Member.ANY)) return Optional.empty();
        var sameParams = named.stream().filter(c -> Member.paramText(c.getParameterTypes()).equals(m.params())).toList();
        if (sameParams.isEmpty()) {
            var found = named.stream().map(c -> Member.paramText(c.getParameterTypes())).distinct().toList();
            return Optional.of(m.key() + m.params() + ": method missing, found " + found);
        }
        var exact = sameParams.stream().filter(c -> c.getReturnType().getSimpleName().equals(m.type())).findFirst();
        if (exact.isEmpty()) {
            return Optional.of(m.key() + m.params() + ": returns " + sameParams.getFirst().getReturnType().getSimpleName()
                + ", expected " + m.type());
        }
        Method method = exact.get();
        var shape = shape(m, Modifier.isStatic(method.getModifiers()));
        if (shape != null) return Optional.of(shape);
        if (m.priv()) {
            var lookup = MethodHandles.privateLookupIn(owner, SELF);
            if (method.getDeclaringClass() == owner) lookup.unreflect(method);
            else lookup.findVirtual(owner, m.name(), MethodType.methodType(method.getReturnType(), method.getParameterTypes()));
        }
        return Optional.empty();
    }

    /** Methods declared by the class and by its superclasses, for members the server class only inherits. */
    private static Method[] hierarchy(Class<?> owner) {
        var all = new java.util.ArrayList<Method>();
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) all.addAll(Arrays.asList(type.getDeclaredMethods()));
        return all.toArray(Method[]::new);
    }

    private static Optional<String> constructor(Class<?> owner, Member m) {
        var found = Arrays.stream(owner.getDeclaredConstructors())
            .filter(c -> m.priv() || Modifier.isPublic(c.getModifiers()))
            .map(c -> Member.paramText(c.getParameterTypes())).toList();
        if (found.contains(m.params())) return Optional.empty();
        return Optional.of(m.key() + m.params() + ": constructor missing, found " + found);
    }

    /** A static member that is expected to be an instance member or the other way round. */
    private static String shape(Member m, boolean actualStatic) {
        if (actualStatic == m.isStatic()) return null;
        return m.key() + ": is " + (actualStatic ? "static" : "not static") + ", expected " + (m.isStatic() ? "static" : "not static");
    }
}
