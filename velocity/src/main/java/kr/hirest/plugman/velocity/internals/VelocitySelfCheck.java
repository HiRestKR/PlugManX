package kr.hirest.plugman.velocity.internals;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.platform.SelfCheck;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Checks by name and signature that every {@link Member} exists in the running proxy and can be reached by a handle,
 * before any class that makes handles is loaded. A class is loaded with {@code Class.forName(name, false, loader)}, so a
 * missing class is a message and not a {@link NoClassDefFoundError}, and no proxy class gets initialised. Any thread; the
 * live part reads only the running proxy.
 */
public final class VelocitySelfCheck {
    /** The proxy version string this build was verified against: the version of the 4.3.1 jar. */
    public static final String VERIFIED_BUILD = "4.3.1";

    private static final MethodHandles.Lookup SELF = MethodHandles.lookup();

    private VelocitySelfCheck() {
    }

    /**
     * The shipped list against the proxy of {@code server}, plus the functional part ({@link LiveChecks}).
     *
     * @param proxy the class loader that holds the proxy classes
     * @param own   the class loader of PlugManX itself
     */
    public static SelfCheck runLive(ProxyServer server, ClassLoader proxy, ClassLoader own) {
        var build = server.getVersion().getVersion();
        var result = run(proxy, MemberList.standard(), build);
        var live = LiveChecks.run(server, proxy, own);
        if (live.isEmpty()) return result;
        var required = new LinkedHashSet<>(result.missingRequired());
        required.addAll(live);
        return new SelfCheck(false, List.copyOf(required), result.missingOptional(), build);
    }

    /** Offline part: members only. Ok when no required member has a problem. */
    public static SelfCheck run(ClassLoader proxy, List<Member> members, String verifiedAgainst) {
        Set<String> required = new LinkedHashSet<>();
        Set<String> optional = new LinkedHashSet<>();
        for (var member : members) {
            problem(proxy, member).ifPresent(text -> (member.required() ? required : optional).add(text));
        }
        return new SelfCheck(required.isEmpty(), List.copyOf(required), List.copyOf(optional), verifiedAgainst);
    }

    /** What is wrong with one member, empty when it is fine. */
    public static Optional<String> problem(ClassLoader proxy, Member member) {
        Class<?> owner;
        try {
            owner = Class.forName(member.owner(), false, proxy);
        } catch (ClassNotFoundException e) {
            return Optional.of(member.owner() + ": class missing");
        } catch (LinkageError e) {
            return Optional.of(member.owner() + ": class cannot be loaded (" + e + ")");
        }
        try {
            return switch (member.kind()) {
                case CLASS -> Optional.empty();
                case FIELD -> field(owner, member, false);
                case SETTER -> field(owner, member, true);
                case METHOD -> method(owner, member);
                case CONSTRUCTOR -> constructor(owner, member);
            };
        } catch (LinkageError | ReflectiveOperationException | RuntimeException e) {
            return Optional.of(member.key() + ": cannot be reached (" + e + ")");
        }
    }

    private static Optional<String> field(Class<?> owner, Member m, boolean write) throws ReflectiveOperationException {
        Field field;
        try {
            field = owner.getDeclaredField(m.name());
        } catch (NoSuchFieldException e) {
            return Optional.of(m.key() + ": field missing");
        }
        var shape = shape(m, Modifier.isStatic(field.getModifiers()));
        if (shape != null) return Optional.of(shape);
        if (!field.getType().getSimpleName().equals(m.type())) {
            return Optional.of(m.key() + ": type is " + field.getType().getSimpleName() + ", expected " + m.type());
        }
        var lookup = MethodHandles.privateLookupIn(owner, SELF);
        if (write) {
            field.setAccessible(true);
            lookup.unreflectSetter(field);
        } else {
            lookup.unreflectVarHandle(field);
        }
        return Optional.empty();
    }

    private static Optional<String> method(Class<?> owner, Member m) throws ReflectiveOperationException {
        var named = new ArrayList<Method>();
        for (var c = owner; c != null; c = c.getSuperclass()) {
            for (var candidate : c.getDeclaredMethods()) if (candidate.getName().equals(m.name())) named.add(candidate);
        }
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
        var method = exact.get();
        var shape = shape(m, Modifier.isStatic(method.getModifiers()));
        if (shape != null) return Optional.of(shape);
        var lookup = MethodHandles.privateLookupIn(owner, SELF);
        var type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        if (m.isStatic()) lookup.findStatic(owner, m.name(), type);
        else lookup.findVirtual(owner, m.name(), type);
        return Optional.empty();
    }

    private static Optional<String> constructor(Class<?> owner, Member m) throws ReflectiveOperationException {
        var found = new ArrayList<String>();
        for (var c : owner.getDeclaredConstructors()) {
            var text = Member.paramText(c.getParameterTypes());
            if (text.equals(m.params())) {
                MethodHandles.privateLookupIn(owner, SELF).unreflectConstructor(c);
                return Optional.empty();
            }
            found.add(text);
        }
        return Optional.of(m.key() + m.params() + ": constructor missing, found " + found);
    }

    /** A static member that is expected to be an instance member or the other way round. */
    private static String shape(Member m, boolean actualStatic) {
        if (actualStatic == m.isStatic()) return null;
        return m.key() + ": is " + (actualStatic ? "static" : "not static") + ", expected " + (m.isStatic() ? "static" : "not static");
    }
}
