package kr.hirest.plugman.core.model;

/**
 * How an operation ended for one plugin. STUCK: still listed, but neither usable nor removable.
 */
public enum Outcome {
    DONE, RESTORED, DOWN, STUCK, UNTOUCHED, SKIPPED
}
