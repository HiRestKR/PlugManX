package kr.hirest.plugman.core.leak;

/**
 * What is known about an unloaded plugin's class loader.
 */
public enum Verdict {
    /**
     * Every loader of the ticket is gone.
     */
    COLLECTED,

    /**
     * Still there, and nothing says that a collection that frees dead loaders has run since the unload.
     */
    WAITING,

    /**
     * Still there although two canaries that were released after the unload were collected: something holds it.
     */
    SUSPECT
}
