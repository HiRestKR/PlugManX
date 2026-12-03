package kr.hirest.plugman.core.model;

import kr.hirest.plugman.core.util.Copies;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Why a step failed, and what stayed behind.
 */
public record Failure(Step step, PluginId id, String message, List<String> residues, Optional<Path> crashDump) {
    public Failure {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(message, "message");
        residues = Copies.list(residues, "residues");
        Objects.requireNonNull(crashDump, "crashDump");
    }
}
