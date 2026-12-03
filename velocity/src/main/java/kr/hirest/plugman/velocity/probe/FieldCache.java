package kr.hirest.plugman.velocity.probe;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The reference fields of the classes a walk meets, found once per class. Only classes of plugins and of the server are
 * read; the fields that the JDK declares are never followed, which is what keeps weak and soft references weak. Local
 * to one walk: it keeps {@code Class} and {@code Field} objects.
 */
final class FieldCache {
    /** @param blocked a reference the walk must not follow, see {@link WalkSettings#transientFields()} */
    record Slot(Field field, int label, boolean blocked) {
    }

    /** The fields one class declares; instance fields and static fields apart. */
    record ClassSlots(Class<?> owner, Slot[] instance, Slot[] statics) {
    }

    private static final Slot[] NONE = new Slot[0];

    private final Labels labels;
    private final Set<String> blocked;
    private final FieldGuard guard;
    private final Map<Class<?>, ClassSlots> declared = new HashMap<>();
    private final Map<Class<?>, ClassSlots[]> chains = new HashMap<>();
    private int skipped;

    FieldCache(Labels labels, Set<String> blocked, FieldGuard guard) {
        this.labels = labels;
        this.blocked = blocked;
        this.guard = guard;
    }

    /** Fields that could not be read so far: not accessible, or their types are missing. */
    int skipped() {
        return skipped;
    }

    /** The class and its superclasses up to the first JDK class, the class itself first. */
    ClassSlots[] chain(Class<?> type) {
        var chain = chains.get(type);
        if (chain == null) {
            var levels = new ArrayList<ClassSlots>();
            for (var level = type; level != null && !ClassKinds.isJdk(level); level = level.getSuperclass()) levels.add(of(level));
            chain = levels.toArray(new ClassSlots[0]);
            chains.put(type, chain);
        }
        return chain;
    }

    private ClassSlots of(Class<?> type) {
        var known = declared.get(type);
        if (known == null) {
            known = build(type);
            declared.put(type, known);
        }
        return known;
    }

    private ClassSlots build(Class<?> type) {
        if (!guard.readable(type)) {
            skipped++;
            return new ClassSlots(type, NONE, NONE);
        }
        Field[] fields;
        try {
            fields = type.getDeclaredFields();
        } catch (LinkageError | RuntimeException unreadable) {
            skipped++;
            return new ClassSlots(type, NONE, NONE);
        }
        var instance = new ArrayList<Slot>();
        var statics = new ArrayList<Slot>();
        for (var field : fields) {
            var kind = field.getType();
            if (kind.isPrimitive() || kind == String.class) continue;
            var isStatic = Modifier.isStatic(field.getModifiers());
            try {
                field.setAccessible(true);
            } catch (RuntimeException inaccessible) {
                skipped++;
                continue;
            }
            var name = type.getName() + "." + field.getName();
            var label = labels.id(isStatic ? HolderText.EDGE_STATIC.text(name) : name);
            var slot = new Slot(field, label, blocked.contains(type.getName() + "#" + field.getName()));
            (isStatic ? statics : instance).add(slot);
        }
        return new ClassSlots(type, instance.toArray(NONE), type.isInterface() ? NONE : statics.toArray(NONE));
    }
}
