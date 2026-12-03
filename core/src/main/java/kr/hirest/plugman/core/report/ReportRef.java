package kr.hirest.plugman.core.report;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Where a report is going to be, known before it is written.
 *
 * @param text  the file for people, {@code .txt}
 * @param json  the file for programs, {@code .json}
 * @param saved completes with true when both files are on disk, false when writing failed
 */
public record ReportRef(String id, Path text, Path json, CompletableFuture<Boolean> saved) {
    public ReportRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(saved, "saved");
    }
}
