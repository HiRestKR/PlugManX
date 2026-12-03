package kr.hirest.plugman.paper.inspect;

import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.NameAndTypeEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reads the constant pool of one class file. Lambdas, method handles, method references and dynamic call sites all keep
 * their targets there, so one pass over the pool finds what the code can call or touch without reading an instruction.
 * Pure: loads nothing.
 */
final class ClassScanner {
    private static final String LIFECYCLE = "io/papermc/paper/plugin/lifecycle/event/types/LifecycleEvents";
    private static final String TAG_PROVIDER = "io/papermc/paper/plugin/lifecycle/event/types/TagEventTypeProvider";
    private static final String REGISTRY_EVENTS = "io/papermc/paper/registry/event/RegistryEvents";
    private static final String REGISTRY_PROVIDER = "io/papermc/paper/registry/event/RegistryEventProvider";
    private static final String BASIC_COMMAND = "Lio/papermc/paper/command/brigadier/BasicCommand;";
    static final String FLAG_REGISTRY = "com/sk89q/worldguard/protection/flags/registry/FlagRegistry";
    private static final String FLAG_REGISTRY_SIMPLE = "com/sk89q/worldguard/protection/flags/registry/SimpleFlagRegistry";
    private static final Set<String> PIPELINE_CHANGES = Set.of("addFirst", "addLast", "addBefore", "addAfter", "replace", "remove");
    private static final Set<String> THREAD_TYPES = Set.of("java/util/Timer", "java/util/concurrent/ThreadPoolExecutor",
        "java/util/concurrent/ScheduledThreadPoolExecutor", "java/util/concurrent/ForkJoinPool");
    /** The fields of {@code RegistryEvents} (26.3); a string constant of this name names one when the class uses that type. */
    private static final Set<String> REGISTRY_FIELDS = Set.of("GAME_EVENT", "TRIM_MATERIAL", "TRIM_PATTERN", "DAMAGE_TYPE",
        "WOLF_VARIANT", "ENCHANTMENT", "JUKEBOX_SONG", "BANNER_PATTERN", "DECORATED_POT_PATTERN", "PAINTING_VARIANT", "INSTRUMENT",
        "CAT_VARIANT", "FROG_VARIANT", "CHICKEN_VARIANT", "COW_VARIANT", "PIG_VARIANT", "ZOMBIE_NAUTILUS_VARIANT",
        "SULFUR_CUBE_ARCHETYPE", "DIALOG");

    private ClassScanner() {
    }

    /**
     * @param bytes a class file whose version this JDK can read
     * @param own   the internal names of all classes of the jar
     * @throws RuntimeException the bytes are not a class file this JDK can parse
     */
    static ClassFacts scan(byte[] bytes, Set<String> own) {
        var model = ClassFile.of().parse(bytes);
        var hits = EnumSet.noneOf(Hit.class);
        var refs = new HashSet<String>();
        var registries = new TreeSet<String>();
        var strings = new HashSet<String>();
        var usesRegistryEvents = false;
        for (var entry : model.constantPool()) {
            switch (entry) {
                case ClassEntry type -> {
                    var name = elementType(type.asInternalName());
                    if (own.contains(name)) refs.add(name);
                    usesRegistryEvents |= name.equals(REGISTRY_EVENTS);
                    typeHit(name, hits);
                }
                case FieldRefEntry field -> fieldHit(field, hits, registries);
                case MethodRefEntry call -> callHit(call, hits);
                case InterfaceMethodRefEntry call -> callHit(call, hits);
                case NameAndTypeEntry nameAndType -> descriptor(nameAndType.type().stringValue(), own, refs);
                case MethodTypeEntry type -> descriptor(type.descriptor().stringValue(), own, refs);
                case StringEntry text -> strings.add(text.stringValue());
                default -> {
                }
            }
        }
        for (var text : strings) {
            var internal = text.replace('.', '/');
            if (internal.indexOf('/') > 0 && own.contains(internal)) refs.add(internal);
            if (usesRegistryEvents && REGISTRY_FIELDS.contains(text)) registries.add(text.toLowerCase(Locale.ROOT));
        }
        var supers = new HashSet<String>();
        model.superclass().ifPresent(s -> supers.add(s.asInternalName()));
        model.interfaces().forEach(i -> supers.add(i.asInternalName()));
        return new ClassFacts(model.thisClass().asInternalName(), hits, refs, supers, registries);
    }

    private static void fieldHit(FieldRefEntry field, Set<Hit> hits, Set<String> registries) {
        var owner = field.owner().asInternalName();
        var name = field.name().stringValue();
        if (owner.equals(LIFECYCLE)) {
            switch (name) {
                case "COMMANDS" -> hits.add(Hit.COMMANDS_EVENT);
                case "TAGS" -> hits.add(Hit.TAGS);
                case "DATAPACK_DISCOVERY" -> hits.add(Hit.DATAPACK_EVENT);
                default -> {
                }
            }
        } else if (owner.equals(REGISTRY_EVENTS)) {
            registries.add(name.toLowerCase(Locale.ROOT));
        }
    }

    private static void callHit(MemberRefEntry call, Set<Hit> hits) {
        var owner = call.owner().asInternalName();
        var name = call.name().stringValue();
        switch (owner) {
            case "java/lang/Thread" -> {
                if (name.equals("<init>") || name.equals("start") || name.equals("ofPlatform") || name.equals("ofVirtual")
                    || name.equals("startVirtualThread")) hits.add(Hit.THREADS);
            }
            case "java/util/concurrent/Executors" -> {
                if (name.startsWith("new")) hits.add(Hit.THREADS);
            }
            case "java/lang/Runtime" -> {
                if (name.equals("addShutdownHook")) hits.add(Hit.SHUTDOWN);
                if (name.equals("load") || name.equals("loadLibrary")) hits.add(Hit.NATIVE);
            }
            case "java/lang/System" -> {
                if (name.equals("load") || name.equals("loadLibrary")) hits.add(Hit.NATIVE);
            }
            case "java/sql/DriverManager" -> {
                if (name.equals("registerDriver")) hits.add(Hit.JDBC);
            }
            case "io/netty/channel/ChannelPipeline", "io/netty/channel/DefaultChannelPipeline" -> {
                if (PIPELINE_CHANGES.contains(name)) hits.add(Hit.NETTY);
            }
            case "com/mojang/brigadier/CommandDispatcher" -> {
                if (name.equals("register") || name.equals("getRoot")) hits.add(Hit.RAW_COMMANDS);
            }
            case "com/mojang/brigadier/tree/CommandNode" -> {
                if (name.equals("addChild")) hits.add(Hit.RAW_COMMANDS);
            }
            case "org/bukkit/plugin/ServicesManager", "org/bukkit/plugin/SimpleServicesManager" -> {
                if (name.equals("register")) hits.add(Hit.SERVICES);
            }
            case FLAG_REGISTRY, FLAG_REGISTRY_SIMPLE -> {
                if (name.equals("register") || name.equals("registerAll")) hits.add(Hit.WORLDGUARD_FLAGS);
            }
            case TAG_PROVIDER -> {
                if (name.equals("preFlatten") || name.equals("postFlatten")) hits.add(Hit.TAGS);
            }
            default -> {
                if (owner.startsWith(REGISTRY_PROVIDER)) {
                    if (name.equals("compose") || name.equals("freeze")) hits.add(Hit.REGISTRY_COMPOSE);
                    if (name.equals("entryAdd")) hits.add(Hit.REGISTRY_ENTRY_ADD);
                } else if (THREAD_TYPES.contains(owner) && name.equals("<init>")) {
                    hits.add(Hit.THREADS);
                }
            }
        }
        var type = call.type().stringValue();
        if (name.equals("addRecipe") && type.startsWith("(Lorg/bukkit/inventory/Recipe;")) hits.add(Hit.RECIPES);
        if (name.equals("registerCommand") && type.contains(BASIC_COMMAND)) hits.add(Hit.REGISTER_COMMAND);
    }

    private static void typeHit(String name, Set<Hit> hits) {
        if (name.startsWith("java/lang/foreign/") || name.equals("com/sun/jna/Native")) hits.add(Hit.NATIVE);
        if (name.equals("net/minecraft/commands/Commands") || name.equals("dev/jorel/commandapi/CommandAPI")
            || name.equals("dev/jorel/commandapi/CommandAPICommand")) hits.add(Hit.RAW_COMMANDS);
    }

    /** The class names of a descriptor that belong to the jar. */
    private static void descriptor(String descriptor, Set<String> own, Set<String> refs) {
        var at = descriptor.indexOf('L');
        while (at >= 0) {
            var end = descriptor.indexOf(';', at);
            if (end < 0) return;
            var name = descriptor.substring(at + 1, end);
            if (own.contains(name)) refs.add(name);
            at = descriptor.indexOf('L', end);
        }
    }

    /** {@code [[La/B;} is the class {@code a/B}. */
    private static String elementType(String name) {
        if (name.isEmpty() || name.charAt(0) != '[') return name;
        var start = name.indexOf('L');
        return start < 0 ? name : name.substring(start + 1, name.length() - 1);
    }
}
