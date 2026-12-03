package kr.hirest.plugman.paper.link;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Which classes of a jar can matter to the two class checks that the main thread makes on every unload, found by reading
 * the class headers, so that the main thread asks its loaders about these few names and not about every class of the jar.
 * Both sets are supersets of what the checks accept: a name in them may still turn out to be nothing, a name left out never
 * is something.
 *
 * <ul>
 *   <li><b>events</b>: a class that declares a static method {@code getHandlerList()} returning {@code HandlerList}, of any
 *       visibility. The handler list cleaner returns at once for every other class.</li>
 *   <li><b>goals</b>: a class whose superclass or interface chain reaches a mob goal. Chains are followed through the jar;
 *       a class outside the jar counts as a goal when its name is under a server goal package, as not a goal under the
 *       JDK, and otherwise the {@link Outside} question decides. The server's package, not the class name, is the marker,
 *       so the names of the Mojang and the Spigot mapping both match.</li>
 * </ul>
 * A class that cannot be read (damaged, newer than this JDK, a closed entry) is in both sets, and so is everything below it.
 * Reads whole classes: any thread but the main one, and without holding the jar's monitor, so that a class loader that
 * reads the same jar is never kept waiting. Loads nothing of the jar and keeps nothing: the result is two sorted lists of
 * class names, as {@link ClassIndex} spells them.
 */
public final class ClassCandidates {
    private static final String[] GOAL_PACKAGES = {"net/minecraft/world/entity/ai/goal/", "com/destroystokyo/paper/entity/ai/"};
    private static final String[] NO_GOAL_PACKAGES = {"java/", "javax/", "jdk/", "sun/"};
    private static final String ACCESSOR_TYPE = "()Lorg/bukkit/event/HandlerList;";

    /** What is known of a class outside the jar. */
    public enum Verdict {
        /** A mob goal. */
        GOAL,
        /** Certainly not a mob goal, and no class above it is one either. */
        NOT_GOAL,
        /** Cannot be told without loading it where it would be loaded: the safe side is a candidate. */
        UNKNOWN
    }

    /** The question about classes outside the jar; any thread, called once per name. */
    @FunctionalInterface
    public interface Outside {
        Verdict verdict(String internalName);
    }

    /** Never knows: every class outside the jar that is not under a known package makes its subclasses candidates. */
    public static final Outside UNKNOWN = name -> Verdict.UNKNOWN;

    /**
     * @param events class names, sorted
     * @param goals  class names, sorted
     */
    public record Found(List<String> events, List<String> goals) {
    }

    private record Facts(List<String> supers, boolean accessor) {
    }

    private final Map<String, Facts> readable = new HashMap<>();
    private final Set<String> unreadable = new HashSet<>();
    private final Map<String, Boolean> reaches = new HashMap<>();
    private final Outside outside;

    private ClassCandidates(Outside outside) {
        this.outside = outside;
    }

    /**
     * @param jar the jar a class loader reads; classes are taken as the loader sees them (the version of this JDK)
     * @throws IOException the jar is missing or was closed; the caller then knows nothing and must not narrow anything
     */
    public static Found scan(JarFile jar, Outside outside) throws IOException {
        if (jar == null) throw new IOException("no jar to read");
        var scan = new ClassCandidates(outside);
        try {
            for (var entry : jar.versionedStream().filter(ClassCandidates::isClass).toList()) scan.read(jar, entry);
        } catch (IllegalStateException closed) {
            throw new IOException("the jar is closed", closed);
        }
        return scan.result();
    }

    private static boolean isClass(JarEntry entry) {
        var name = entry.getName();
        return name.endsWith(".class") && !name.startsWith("META-INF/") && !name.endsWith("-info.class");
    }

    private void read(JarFile jar, JarEntry entry) {
        var name = entry.getName().substring(0, entry.getName().length() - ".class".length());
        byte[] bytes;
        try (var in = jar.getInputStream(entry)) {
            bytes = in.readAllBytes();
        } catch (IOException | SecurityException e) {
            unreadable.add(name);
            return;
        }
        try {
            var model = ClassFile.of().parse(bytes);
            var supers = new ArrayList<String>();
            model.superclass().ifPresent(type -> supers.add(type.asInternalName()));
            for (ClassEntry type : model.interfaces()) supers.add(type.asInternalName());
            var accessor = false;
            for (var method : model.methods()) {
                if (method.flags().has(AccessFlag.STATIC) && method.methodName().equalsString("getHandlerList")
                    && method.methodType().equalsString(ACCESSOR_TYPE)) accessor = true;
            }
            readable.put(name, new Facts(supers, accessor));
        } catch (RuntimeException | LinkageError damaged) {
            unreadable.add(name);
        }
    }

    private Found result() {
        var events = new TreeSet<String>();
        var goals = new TreeSet<String>();
        for (var name : unreadable) {
            events.add(dotted(name));
            goals.add(dotted(name));
        }
        for (var one : readable.entrySet()) {
            if (one.getValue().accessor) events.add(dotted(one.getKey()));
            if (reaches(one.getKey())) goals.add(dotted(one.getKey()));
        }
        return new Found(List.copyOf(events), List.copyOf(goals));
    }

    private static String dotted(String internal) {
        return internal.replace('/', '.');
    }

    /** True when the class of the jar may be, or may have above it, a mob goal. */
    private boolean reaches(String name) {
        var known = reaches.get(name);
        if (known != null) return known;
        var facts = readable.get(name);
        if (facts == null) return true;
        reaches.put(name, true);
        var found = false;
        for (var type : facts.supers) {
            if (readable.containsKey(type) ? reaches(type) : unreadable.contains(type) || outsideGoal(type)) {
                found = true;
                break;
            }
        }
        reaches.put(name, found);
        return found;
    }

    private boolean outsideGoal(String name) {
        var known = reaches.get(name);
        if (known != null) return known;
        var answer = ask(name);
        reaches.put(name, answer);
        return answer;
    }

    private boolean ask(String name) {
        for (var prefix : GOAL_PACKAGES) if (name.startsWith(prefix)) return true;
        for (var prefix : NO_GOAL_PACKAGES) if (name.startsWith(prefix)) return false;
        try {
            return outside.verdict(name) != Verdict.NOT_GOAL;
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }
}
