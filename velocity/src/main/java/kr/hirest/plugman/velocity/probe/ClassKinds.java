package kr.hirest.plugman.velocity.probe;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * What a walk does with an object of a class, decided once per class. Local to one walk: it keeps {@code Class} objects,
 * which may be the old plugin's.
 */
final class ClassKinds {
    enum Kind {
        /** Nothing to look into: strings, boxes, JDK objects, primitive arrays. */
        LEAF,
        ARRAY,
        /** An exact JDK collection, map, Optional or AtomicReference that is read through its own iterator. */
        LISTED,
        /** A JDK collection or map that is not on the list: not read, counted as skipped. */
        OPAQUE,
        /** A {@code Class} object: only asked whom it belongs to. */
        CLASS,
        /** A class of a plugin or of the server: its fields are read. */
        FIELDS
    }

    /**
     * @param target             the class, or the element class of an array, was defined by one of the old loaders
     * @param loader             instances are class loaders
     * @param inheritsContainer  a class of a plugin or the server that is also a JDK collection or map; its elements are
     *                           out of reach, only its own fields are read
     */
    record Info(Kind kind, boolean target, boolean loader, boolean inheritsContainer) {
    }

    private final LoaderSet owned;
    private final Map<Class<?>, Info> known = new HashMap<>();

    ClassKinds(LoaderSet owned) {
        this.owned = owned;
    }

    Info of(Class<?> type) {
        var info = known.get(type);
        if (info == null) {
            info = compute(type);
            known.put(type, info);
        }
        return info;
    }

    /** True for a class of the JDK itself: defined by the boot or platform loader in a named module. */
    static boolean isJdk(Class<?> type) {
        var loader = type.getClassLoader();
        return type.getModule().isNamed() && (loader == null || loader == ClassLoader.getPlatformClassLoader());
    }

    private Info compute(Class<?> type) {
        var target = owned.ownsClass(type);
        var loader = ClassLoader.class.isAssignableFrom(type);
        var container = Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type);
        Kind kind;
        if (type.isArray()) kind = type.getComponentType().isPrimitive() ? Kind.LEAF : Kind.ARRAY;
        else if (type == Class.class) kind = Kind.CLASS;
        else if (Containers.listed(type)) kind = Kind.LISTED;
        else if (isJdk(type)) kind = container ? Kind.OPAQUE : Kind.LEAF;
        else kind = Kind.FIELDS;
        return new Info(kind, target, loader, kind == Kind.FIELDS && container);
    }
}
