package kr.hirest.plugman.core.model;

/**
 * Kind of a plugin. BUKKIT or PAPER is decided by the provider type, not by the descriptor file.
 */
public enum PluginKind {
    BUKKIT, PAPER, VELOCITY
}
