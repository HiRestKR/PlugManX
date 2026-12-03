package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanerTest {
    @TempDir
    Path folder;

    private final TargetRef target = new TargetRef(FakePlugins.meta("Target"), null, List.of());

    private interface Body {
        void run(CleanRun run) throws Exception;
    }

    private static CleanStep step(String name, boolean fatal, List<String> log, Body body) {
        return new CleanStep() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public boolean fatal() {
                return fatal;
            }

            @Override
            public void run(CleanRun run) throws Exception {
                log.add(name);
                body.run(run);
            }
        };
    }

    @Test
    void stepsRunInTheOrderGiven() {
        var log = new ArrayList<String>();
        var cleaner = new Cleaner(List.of(step("one", false, log, r -> {
        }), step("two", false, log, r -> {
        }), step("three", false, log, r -> {
        })), reason -> "");
        cleaner.run(target);
        assertEquals(List.of("one", "two", "three"), log);
        assertEquals(List.of("one", "two", "three"), cleaner.stepNames());
    }

    @Test
    void aFailingStepDoesNotStopTheOthersAndIsRecordedWithItsFlag() {
        var log = new ArrayList<String>();
        var boom = new IllegalStateException("boom");
        var error = new NoClassDefFoundError("gone");
        var report = new Cleaner(List.of(
            step("a", false, log, r -> {
                throw boom;
            }),
            step("b", true, log, r -> {
                throw error;
            }),
            step("c", true, log, r -> r.count(MessageKey.CLEAN_RECIPES, 2))), reason -> "").run(target);
        assertEquals(List.of("a", "b", "c"), log);
        assertEquals(List.of("a", "b"), report.failures().stream().map(StepFailure::step).toList());
        assertEquals(List.of("java.lang.IllegalStateException", "java.lang.NoClassDefFoundError"), report.failures().stream().map(StepFailure::type).toList());
        assertEquals(List.of(false, true), report.failures().stream().map(StepFailure::fatal).toList());
        assertTrue(report.failures().getFirst().trace().contains("CleanerTest"), "the stack text is kept");
        assertEquals(List.of(new CleanCount("recipes", 2)), report.counts());
        assertTrue(report.withErrors());
        assertTrue(report.fatal());
        assertEquals("a: java.lang.IllegalStateException: boom", report.failures().getFirst().message());
    }

    @Test
    void aNonFatalFailureIsNotFatal() {
        var report = new Cleaner(List.of(step("a", false, new ArrayList<>(), r -> {
            throw new IllegalStateException();
        })), reason -> "").run(target);
        assertTrue(report.withErrors());
        assertFalse(report.fatal());
    }

    @Test
    void whatAStepCountedBeforeItThrewIsKept() {
        var report = new Cleaner(List.of(step("a", false, new ArrayList<>(), r -> {
            r.count(MessageKey.CLEAN_GLOBAL_TASKS, 3);
            throw new IllegalStateException();
        })), reason -> "").run(target);
        assertEquals(List.of(new CleanCount("global-tasks", 3)), report.counts());
    }

    @Test
    void countsOfOneKindAreAddedAndZeroIsIgnored() {
        var report = new Cleaner(List.of(
            step("a", false, new ArrayList<>(), r -> {
                r.count(MessageKey.CLEAN_PERMISSIONS, 2);
                r.count(MessageKey.CLEAN_ATTACHMENTS, 0);
            }),
            step("b", false, new ArrayList<>(), r -> {
                r.count(MessageKey.CLEAN_PERMISSIONS, 3);
                r.count(MessageKey.CLEAN_ATTACHMENTS, -1);
            })), reason -> "").run(target);
        assertEquals(List.of(new CleanCount("permissions", 5)), report.counts());
    }

    @Test
    void aKeyOutsideTheCleanSectionIsAFailureOfTheStepThatUsedIt() {
        var report = new Cleaner(List.of(step("a", false, new ArrayList<>(), r -> r.count(MessageKey.RESIDUE_TASK, 1))), reason -> "").run(target);
        assertEquals("java.lang.IllegalArgumentException", report.failures().getFirst().type());
        assertEquals(List.of(), report.counts());
    }

    @Test
    void residuesAreFinishedTextFromTheMessageCatalogue() {
        var messages = new Messages(folder, InstantSource.system(), reason -> {
        });
        var report = new Cleaner(List.of(step("a", false, new ArrayList<>(), r -> {
            r.residue(MessageKey.RESIDUE_PERMISSION, "tp.node");
            r.residue(MessageKey.RESIDUE_PERMISSION, "tp.node");
            r.residue(MessageKey.RESIDUE_TASK, "worker-7");
        })), messages::plain).run(target);
        assertEquals(2, report.residues().size(), "equal lines once");
        assertTrue(report.residues().get(0).contains("tp.node"), report.residues().get(0));
        assertTrue(report.residues().get(1).contains("worker-7"), report.residues().get(1));
    }

    @Test
    void theStepsSeeTheTarget() {
        var seen = new ArrayList<TargetRef>();
        new Cleaner(List.of(step("a", false, new ArrayList<>(), r -> seen.add(r.target()))), reason -> "").run(target);
        assertSame(target, seen.getFirst());
    }

    @Test
    void anInterruptedStepKeepsTheInterruptFlag() {
        try {
            var report = new Cleaner(List.of(step("a", false, new ArrayList<>(), r -> {
                throw new InterruptedException();
            })), reason -> "").run(target);
            assertTrue(report.withErrors());
            assertTrue(Thread.interrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void twoReportsAddUp() {
        var one = new Cleaner(List.of(step("a", false, new ArrayList<>(), r -> {
            r.count(MessageKey.CLEAN_RECIPES, 1);
            r.residue(MessageKey.RESIDUE_TASK, "x");
        })), reason -> "x").run(target);
        var two = new Cleaner(List.of(step("b", true, new ArrayList<>(), r -> {
            r.count(MessageKey.CLEAN_RECIPES, 4);
            r.count(MessageKey.CLEAN_TASKS, 1);
            r.residue(MessageKey.RESIDUE_TASK, "x");
            throw new IllegalStateException();
        })), reason -> "x").run(target);
        var both = one.plus(two);
        assertEquals(List.of(new CleanCount("recipes", 5), new CleanCount("tasks", 1)), both.counts());
        assertEquals(List.of("x"), both.residues());
        assertEquals(1, both.failures().size());
        assertTrue(both.fatal());
        assertEquals(CleanReport.empty(), CleanReport.empty().plus(CleanReport.empty()));
    }
}
