package kr.hirest.plugman.paper.inspect;

/**
 * The registries of the running server, for the question whether the entries of a bundled data pack exist already. Supplied
 * by the engine package. A frozen registry can be read from any thread, so this is called from the async threads of the
 * inspector and must not wait for the main thread.
 */
public interface LiveRegistries {
    /**
     * @param registry id of the registry, for example {@code minecraft:enchantment} or {@code minecraft:worldgen/biome}
     * @param key      id of the entry as the server names it: {@code namespace:path}, the path may hold slashes
     * @return whether the registry holds the entry
     */
    boolean has(String registry, String key);

    /**
     * The data pack format of this server, for the overlays of a bundled pack; an overlay that names formats applies only
     * when this one is among them.
     *
     * @return the format, or -1 when unknown: then every overlay counts
     */
    default int dataPackFormat() {
        return -1;
    }
}
