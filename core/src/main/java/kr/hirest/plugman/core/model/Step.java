package kr.hirest.plugman.core.model;

/**
 * A step of an operation.
 */
public enum Step {
    PLAN, PREPARE, STATE_SAVE, DISABLE, CLEAN, VERIFY_CLEAN, QUIET, LOAD, ENABLE, COMMANDS, DATA, FINISH, STATE_RESTORE,
    ROLLBACK, TRACK
}
