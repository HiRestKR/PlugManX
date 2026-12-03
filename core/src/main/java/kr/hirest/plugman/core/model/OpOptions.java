package kr.hirest.plugman.core.model;

import java.util.Objects;

/**
 * Options of an operation.
 */
public record OpOptions(boolean data, boolean force, DependentsMode dependents) {
    public OpOptions {
        Objects.requireNonNull(dependents, "dependents");
    }
}
