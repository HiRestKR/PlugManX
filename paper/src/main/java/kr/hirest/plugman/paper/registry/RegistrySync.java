package kr.hirest.plugman.paper.registry;

/**
 * When a registry may be written while the server runs. Clients learn the registries only while they join, and a client
 * that meets an id it does not know drops its connection.
 */
public enum RegistrySync {
    /** Only while nobody is connected, in any phase. */
    ONLY_WITHOUT_CONNECTIONS;

    /** The decided policy (05 U1). */
    public static RegistrySync policy() {
        return ONLY_WITHOUT_CONNECTIONS;
    }

    boolean allows(Connections now) {
        return now.players() == 0 && now.open() == 0 && now.pending() == 0;
    }
}
