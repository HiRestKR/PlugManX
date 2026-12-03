package kr.hirest.plugman.paper.link;

/**
 * Asks a class loader which classes it has already resolved, without loading anything. The engine package implements it
 * with {@code ClassLoader.findLoadedClass}, which is protected; the self-check says whether that is reachable.
 */
public interface LoadedClasses {
    /** Whether {@link #find} works. When it does not, nothing can be said about which plugin uses which. */
    boolean available();

    /**
     * What {@code loader} has recorded for {@code name}: a class it defined itself, or one that it resolved from another
     * loader. Never loads, links or initialises a class.
     *
     * @param name binary name, {@code a.b.C$D}
     * @return the class, or null when the loader never resolved the name
     */
    Class<?> find(ClassLoader loader, String name);

    /**
     * The class loader that holds the libraries of the plugin that {@code pluginLoader} belongs to.
     *
     * @return that loader, or null when the plugin has none
     */
    ClassLoader libraries(ClassLoader pluginLoader);
}
