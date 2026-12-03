package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.util.Copies;

import java.util.List;

/**
 * What the end of an operation did: late cleaning and the single resend of the command trees.
 *
 * @param residues finished lines: what the operation should not have left and could not take away
 */
public record FinishReport(List<CleanCount> cleaned, int resent, int resendSkipped, List<String> residues) {
    public FinishReport {
        cleaned = Copies.list(cleaned, "cleaned");
        residues = Copies.list(residues, "residues");
    }

    public FinishReport(List<CleanCount> cleaned, int resent, int resendSkipped) {
        this(cleaned, resent, resendSkipped, List.of());
    }
}
