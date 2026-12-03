package kr.hirest.plugman.velocity;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.SelfCheck;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StartupLinesTest {
    private static List<Reason> lines(SelfCheck check, boolean warn, boolean debug) {
        return StartupLines.of(check, "4.3.1", warn, debug, 7);
    }

    private static SelfCheck check(boolean ok, String build) {
        return new SelfCheck(ok, ok ? List.of() : List.of("a#b"), List.of(), build);
    }

    @Test
    void theVerifiedBuildAddsNothing() {
        assertEquals(List.of(), lines(check(true, "4.3.1"), true, false));
    }

    @Test
    void anotherBuildAddsTheWarningOnlyWhenTheConfigWantsIt() {
        assertEquals(List.of(Reason.of(MessageKey.START_UNVERIFIED, "4.3.2", "4.3.1")), lines(check(true, "4.3.2"), true, false));
        assertEquals(List.of(), lines(check(true, "4.3.2"), false, false));
    }

    @Test
    void aFailedCheckIsSaidByCore() {
        assertEquals(List.of(), lines(check(false, "5.0"), true, false));
    }

    @Test
    void theDebugFlagAddsTheTimeOfTheCheck() {
        var debug = Reason.of(MessageKey.DEBUG_STEP, "SELF_CHECK", "*", "7");
        assertEquals(debug, lines(check(true, "4.3.1"), true, true).getLast());
        assertEquals(debug, lines(check(false, "4.3.1"), true, true).getLast());
    }
}
