package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.util.Copies;

import java.util.List;
import java.util.Objects;

/**
 * Whether every server internal in use is there. Not ok: no operation may run.
 */
public record SelfCheck(boolean ok, List<String> missingRequired, List<String> missingOptional, String verifiedAgainst) {
    public SelfCheck {
        missingRequired = Copies.list(missingRequired, "missingRequired");
        missingOptional = Copies.list(missingOptional, "missingOptional");
        Objects.requireNonNull(verifiedAgainst, "verifiedAgainst");
    }
}
