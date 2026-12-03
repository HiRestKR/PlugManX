package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.velocity.internals.CapturedCheck;
import kr.hirest.plugman.velocity.internals.CapturedValues;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The captured-value read of the command owner test, and its start-up proof against the proxy's own registrars. */
class CapturedCheckTest extends CleanerTest {
    @Test
    void theProxysOwnSimpleAndRawRegistrarsBuildNodesWhoseCapturedValuesCanBeRead() {
        assertEquals(Optional.empty(), CapturedCheck.problem(world.internals));
    }

    @Test
    void aLambdaGivesWhatItCapturedAndAnEmptyListWhenItCapturedNothing() {
        var thing = new Object();
        Runnable capturing = () -> thing.hashCode();
        Runnable plain = () -> {
        };
        assertSame(thing, CapturedValues.read(capturing).orElseThrow().getFirst());
        assertEquals(Optional.of(List.of()), CapturedValues.read(plain));
    }
}
