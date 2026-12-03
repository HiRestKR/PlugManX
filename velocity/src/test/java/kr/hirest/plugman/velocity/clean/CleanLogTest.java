package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.testkit.Fakes;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The counting and the identity rules that need no proxy. */
class CleanLogTest {
    private static CleanLog log() {
        return new CleanLog(reason -> reason.key().path() + reason.args());
    }

    @Test
    void countsAreKeyedBySuffixAndSummedAcrossPasses() {
        var log = log();
        log.count(MessageKey.CLEAN_COMMANDS, 2);
        log.count(MessageKey.CLEAN_LISTENERS, 3);
        log.count(MessageKey.CLEAN_COMMANDS, 1);
        log.count(MessageKey.CLEAN_TASKS, 0);
        assertEquals(List.of(new CleanCount("commands", 3), new CleanCount("listeners", 3)), log.counts());
        assertThrows(IllegalArgumentException.class, () -> log.count(MessageKey.RESIDUE_TASK, 1));
    }

    @Test
    void aResidueIsFinishedTextKeptOnceWithNumbersAsStrings() {
        var log = log();
        log.residue(MessageKey.RESIDUE_REMAINING, MessageKey.CLEAN_TASKS, 3, "where");
        log.residue(MessageKey.RESIDUE_REMAINING, MessageKey.CLEAN_TASKS, 3, "where");
        assertEquals(List.of("residue.remaining[CLEAN_TASKS, 3, where]"), log.residues());
    }

    @Test
    void aFailingItemIsRecordedAndTheNextOneStillRuns() {
        var log = log();
        var ran = new boolean[1];
        assertFalse(log.guard(MessageKey.CLEAN_COMMANDS, () -> {
            throw new IllegalStateException("boom");
        }));
        assertTrue(log.guard(MessageKey.CLEAN_COMMANDS, () -> ran[0] = true));
        assertTrue(ran[0]);
        assertEquals(1, log.residues().size());
        assertTrue(log.residues().getFirst().startsWith("residue.step-failed[CLEAN_COMMANDS, java.lang.IllegalStateException: boom"), log.residues().toString());
    }

    /** An exception from plugin code whose message cannot be read. */
    private static final class Hostile2 extends RuntimeException {
        @Override
        public String getMessage() {
            throw new IllegalStateException("no message");
        }
    }

    @Test
    void anExceptionWhoseMessageCannotBeReadIsStillRecordedAndTheUnloadGoesOn() {
        var log = log();
        assertFalse(log.guard(MessageKey.CLEAN_TRANSLATORS, () -> {
            throw new Hostile2();
        }));
        assertTrue(log.guard(MessageKey.CLEAN_TRANSLATORS, () -> {
        }));
        assertEquals(1, log.residues().size());
        assertTrue(log.residues().getFirst().contains("Hostile2"), log.residues().toString());
    }

    @Test
    void anInterruptIsPassedOnToTheThread() {
        var log = log();
        try {
            log.guard(MessageKey.CLEAN_TASKS, () -> {
                throw new InterruptedException();
            });
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    /** A plugin whose equals, hashCode and toString fail: the target must never call them. */
    private static final class Hostile {
        @Override
        public boolean equals(Object other) {
            throw new AssertionError("equals");
        }

        @Override
        public int hashCode() {
            throw new AssertionError("hashCode");
        }

        @Override
        public String toString() {
            throw new AssertionError("toString");
        }
    }

    @Test
    void aTargetNeverCallsMethodsOfThePlugin() {
        var plugin = new Hostile();
        var container = new Fakes.Container("hostile", plugin);
        var target = CleanTarget.of(container);
        assertTrue(target.holds(plugin));
        assertTrue(target.holds(container));
        assertFalse(target.holds(new Object()));
        assertTrue(target.owns(plugin));
        assertTrue(target.owns(Hostile.class));
        assertFalse(target.owns(null));
        assertEquals("CleanTarget[hostile]", target.toString());
        assertThrows(IllegalArgumentException.class, () -> CleanTarget.of(new Fakes.Container("empty", null)));
    }
}
