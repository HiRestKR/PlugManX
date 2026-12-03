package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StepClockTest {
    private static final PluginId A = new PluginId("A");

    private final AtomicLong now = new AtomicLong();
    private final StepClock clock = new StepClock(now::get);

    @Test
    void waitingIsSubtractedFromTheScopeAroundItAndIsNoOwnTime() {
        try (var step = clock.enter(Step.DISABLE, A)) {
            now.addAndGet(5);
            try (var wait = clock.waiting(Step.DISABLE, A)) {
                now.addAndGet(300);
            }
            now.addAndGet(2);
        }
        assertEquals(List.of(new StepTiming(Step.DISABLE, A, 7, 0, 300, 0, 0, false)), clock.timings());
        assertEquals(7, clock.ownMainNanos());
    }

    @Test
    void codeOfThePluginInsideAWaitStaysCodeOfThePlugin() {
        try (var step = clock.enter(Step.CLEAN, A); var wait = clock.waiting(Step.CLEAN, A)) {
            now.addAndGet(10);
            try (var code = clock.pluginCode(Step.CLEAN, A)) {
                now.addAndGet(40);
            }
        }
        assertEquals(0, clock.ownMainNanos());
        var timings = clock.timings();
        assertEquals(10, timings.stream().mapToLong(StepTiming::waitNanos).sum());
        assertEquals(40, timings.stream().filter(StepTiming::pluginCode).mapToLong(StepTiming::mainNanos).sum());
    }
}
