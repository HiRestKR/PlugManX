package kr.hirest.plugman.velocity.probe;

/** Asks a class loader which classes it has already resolved, without loading anything. Any thread. */
@FunctionalInterface
interface LoadedClasses {
    /**
     * What {@code loader} has recorded for {@code name}: a class it defined itself, or one that it resolved from another
     * loader. Never loads, links or initialises a class.
     *
     * @param name binary name, {@code a.b.C$D}
     * @return the class, or null when the loader never resolved the name
     */
    Class<?> find(ClassLoader loader, String name);
}
