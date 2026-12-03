package kr.hirest.plugman.velocity.platform;

/** How far the proxy is on its way out. A plugin that goes live in a later phase has missed the events of the earlier ones. */
public enum ProxyPhase {
    RUNNING,
    /** {@code ProxyPreShutdownEvent} was fired. */
    PRE_SHUTDOWN,
    /** {@code ProxyShutdownEvent} was fired. */
    SHUTDOWN
}
