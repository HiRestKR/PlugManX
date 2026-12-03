package kr.hirest.plugman.paper.check;

import kr.hirest.plugman.core.platform.SelfCheck;

import java.util.ArrayList;
import java.util.Optional;

/**
 * The only place that decides whether {@link Internals} is loaded: it is touched when the self-check is ok and never
 * otherwise, so a server that lacks an internal gets a message and not a {@link NoClassDefFoundError}. Any thread.
 */
public final class InternalsGate {
    private InternalsGate() {
    }

    /**
     * What the self-check found and, when it is ok, the resolved internals. A required member that passed by name but
     * cannot be reached by a handle turns the result into a failed one that names it.
     */
    public record Opened(SelfCheck selfCheck, Optional<Internals> internals) {
    }

    public static Opened open(SelfCheck check) {
        if (!check.ok()) return new Opened(check, Optional.empty());
        try {
            return new Opened(check, Optional.of(Internals.resolve()));
        } catch (MissingInternalException e) {
            var missing = new ArrayList<>(check.missingRequired());
            missing.add(e.member() + ": cannot be reached" + (e.getCause() == null ? "" : " (" + e.getCause() + ")"));
            return new Opened(new SelfCheck(false, missing, check.missingOptional(), check.verifiedAgainst()), Optional.empty());
        }
    }
}
