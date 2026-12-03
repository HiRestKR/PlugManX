package kr.hirest.plugman.core.model;

/**
 * How far a feature works at runtime. The planner refuses FORCE_ONLY without {@code --force}.
 */
public enum Support {
    WORKS, NEEDS_DATA, FORCE_ONLY, REFUSED
}
