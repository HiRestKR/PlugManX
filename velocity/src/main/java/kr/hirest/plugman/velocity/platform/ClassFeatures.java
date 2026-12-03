package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.Support;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.util.Set;

/**
 * What one class file says about the features that matter when a plugin is loaded or unloaded: from its constant pool
 * (the classes and methods it refers to), its interfaces, and its {@code @Subscribe} methods. Pure; reads the bytes and
 * loads nothing.
 *
 * <p>A reference is a hint, not proof that the code runs, and a plugin can reach the same thing by reflection. The hint
 * is enough for a plan risk line or a {@code --force} requirement.
 */
final class ClassFeatures {
    private static final String EVENTS = "com/velocitypowered/api/event/";
    private static final String SUBSCRIBE = "L" + EVENTS + "Subscribe;";
    private static final String CONTINUATION = "L" + EVENTS + "Continuation;";
    private static final String EVENT_TASK_RETURN = ")L" + EVENTS + "EventTask;";
    private static final Set<String> PIPELINE_CHANGES = Set.of("addFirst", "addLast", "addBefore", "addAfter", "replace", "remove");
    private static final Set<String> THREAD_FACTORIES = Set.of("java/util/Timer", "java/util/concurrent/ThreadPoolExecutor",
        "java/util/concurrent/ScheduledThreadPoolExecutor", "java/util/concurrent/ForkJoinPool");

    private ClassFeatures() {
    }

    /**
     * @param bytes the class file
     * @param out   receives what is found; the place is the class name
     * @throws IllegalArgumentException the bytes are not a class file this JDK can read
     */
    static void scan(byte[] bytes, Findings out) {
        var model = ClassFile.of().parse(bytes);
        var place = model.thisClass().asInternalName().replace('/', '.');
        for (var entry : model.constantPool()) {
            switch (entry) {
                case MethodRefEntry call -> call(call, place, out);
                case InterfaceMethodRefEntry call -> call(call, place, out);
                case ClassEntry type -> type(type.asInternalName(), place, out);
                case StringEntry text -> text(text.stringValue(), place, out);
                default -> {
                }
            }
        }
        for (var type : model.interfaces()) {
            if (type.asInternalName().equals("java/sql/Driver")) out.add(Feature.JDBC_DRIVER, Support.WORKS, place);
        }
        for (var method : model.methods()) loginPath(method, place, out);
    }

    private static void call(MemberRefEntry ref, String place, Findings out) {
        var owner = ref.owner().asInternalName();
        var name = ref.name().stringValue();
        switch (owner) {
            case "java/lang/Thread" -> {
                if (name.equals("start") || name.equals("ofPlatform") || name.equals("ofVirtual")) {
                    out.add(Feature.OWN_THREADS, Support.WORKS, place);
                }
            }
            case "java/util/concurrent/Executors" -> {
                if (name.startsWith("new")) out.add(Feature.OWN_THREADS, Support.WORKS, place);
            }
            case "java/lang/Runtime" -> {
                if (name.equals("addShutdownHook")) out.add(Feature.SHUTDOWN_HOOK, Support.WORKS, place);
                if (name.equals("loadLibrary") || name.equals("load")) out.add(Feature.NATIVE_CODE, Support.WORKS, place);
            }
            case "java/lang/System" -> {
                if (name.equals("loadLibrary") || name.equals("load")) out.add(Feature.NATIVE_CODE, Support.WORKS, place);
            }
            case "java/sql/DriverManager" -> {
                if (name.equals("registerDriver")) out.add(Feature.JDBC_DRIVER, Support.WORKS, place);
            }
            case "io/netty/channel/ChannelPipeline", "io/netty/channel/DefaultChannelPipeline" -> {
                if (PIPELINE_CHANGES.contains(name)) out.add(Feature.NETTY_HANDLER, Support.FORCE_ONLY, place);
            }
            case EVENTS + "permission/PermissionsSetupEvent" -> {
                if (name.equals("setProvider")) out.add(Feature.PERMISSION_PROVIDER, Support.WORKS, place);
            }
            default -> {
                if (THREAD_FACTORIES.contains(owner) && name.equals("<init>")) out.add(Feature.OWN_THREADS, Support.WORKS, place);
                if (owner.startsWith("com/velocitypowered/proxy/event/") && name.equals("registerHandlerAdapter")) {
                    out.add(Feature.HANDLER_ADAPTER, Support.WORKS, place);
                }
            }
        }
    }

    /** The packet registries are out of reach of the API: most plugins that change them name the class in a text. */
    private static void text(String value, String place, Findings out) {
        if (value.startsWith("com.velocitypowered.proxy.protocol.StateRegistry")) out.add(Feature.PACKET_REGISTRY, Support.FORCE_ONLY, place);
    }

    private static void type(String internalName, String place, Findings out) {
        if (internalName.startsWith("com/velocitypowered/proxy/protocol/StateRegistry")) {
            out.add(Feature.PACKET_REGISTRY, Support.FORCE_ONLY, place);
        } else if (internalName.startsWith("com/velocitypowered/proxy/network/")) {
            out.add(Feature.NETTY_HANDLER, Support.FORCE_ONLY, place);
        } else if (internalName.equals("com/velocitypowered/proxy/event/CustomHandlerAdapter")) {
            out.add(Feature.HANDLER_ADAPTER, Support.WORKS, place);
        }
    }

    /**
     * A {@code @Subscribe} method of a login event that takes a {@code Continuation} or returns an {@code EventTask} can
     * suspend the login of a player; if the plugin is taken down meanwhile, the player stays in the login (06-amendments B7).
     */
    private static void loginPath(MethodModel method, String place, Findings out) {
        var descriptor = method.methodType().stringValue();
        if (!descriptor.contains(CONTINUATION) && !descriptor.contains(EVENT_TASK_RETURN)) return;
        var annotations = method.findAttribute(Attributes.runtimeVisibleAnnotations());
        if (annotations.isEmpty() || annotations.get().annotations().stream().noneMatch(a -> a.className().stringValue().equals(SUBSCRIBE))) {
            return;
        }
        var event = firstParameter(descriptor);
        if (event != null && LoginEvents.NAMES.contains(event)) {
            out.add(Feature.LOGIN_PATH, Support.WORKS, place + "#" + method.methodName().stringValue() + "(" + event + ")");
        }
    }

    /** Simple name of the first parameter type if it is an event of the proxy API, otherwise null. */
    private static String firstParameter(String descriptor) {
        var prefix = "(L" + EVENTS;
        if (!descriptor.startsWith(prefix)) return null;
        var end = descriptor.indexOf(';');
        var name = descriptor.substring(prefix.length(), end);
        return name.substring(name.lastIndexOf('/') + 1);
    }
}
