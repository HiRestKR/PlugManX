package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import kr.hirest.plugman.core.model.Support;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultLinesTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");
    private static final String TIME = "\nPlugManX 0.0 ms, 플러그인(서버의 끄기 작업 포함) 0.0 ms";
    @TempDir
    Path root;

    private String lines(Plan plan, Result result) {
        var messages = new Messages(root, InstantSource.system(), reason -> {
        });
        return new ResultLines(messages, path -> path.getFileName().toString()).of(plan, result, Map.of(A, "2"), "1.5").stream()
            .map(PlainTextComponentSerializer.plainText()::serialize).collect(Collectors.joining("\n"));
    }

    private static Plan plan(Op op, boolean all) {
        return new Plan(op, all ? List.of() : List.of(A), all, new OpOptions(false, false, DependentsMode.LINKED), List.of(B, A), List.of(A, B),
            Map.of(), List.of(), List.of(), List.of(), Optional.empty(), "f");
    }

    private static Result result(Op op, Outcome a, Outcome b, boolean rolledBack, Failure... failures) {
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        outcomes.put(A, a);
        outcomes.put(B, b);
        return new Result(op, failures.length == 0, outcomes, List.of(), rolledBack, List.of(failures), List.of(), List.of(), List.of(),
            List.of(), 0, 0, Instant.EPOCH);
    }

    private static Failure failure(Step step, PluginId id) {
        return new Failure(step, id, "why", List.of(), Optional.empty());
    }

    @Test
    void everyDetailHasItsLine() {
        var failure = new Failure(Step.ENABLE, A, "boom", List.of("left"), Optional.of(Path.of("x", "crash.txt")));
        var timings = List.of(new StepTiming(Step.CLEAN, A, 60_000_000, 0, 0, 0, 0, false), new StepTiming(Step.ENABLE, A, 5_000_000, 0, 0, 0, 0, true));
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        outcomes.put(A, Outcome.RESTORED);
        outcomes.put(B, Outcome.STUCK);
        var skip = new Skip(new PluginId("S"), Reason.of(MessageKey.SKIP_PROTECTED));
        var result = new Result(Op.RELOAD, false, outcomes, List.of(skip, skip), false, List.of(failure), timings,
            List.of(new CleanCount("listeners", 3), new CleanCount("tasks", 1)), List.of("task x"),
            List.of(new FeatureFinding(A, Feature.TAGS, Support.NEEDS_DATA, "e")), 4, 1, Instant.EPOCH);
        assertEquals("""
            다시 불러오지 못했습니다: A
            함께 처리: B
            건너뜀: S (보호됨)
            적용 안 됨: A (태그)
            켜기 단계에서 실패: A - boom
            남음: left
            오류 기록: crash.txt
            되돌린 플러그인: A
            내리지 못한 플러그인: B. 서버를 다시 시작하세요.
            정리: 이벤트 3, 작업 1
            명령어 목록을 다시 보냄: 4명, 건너뜀 1명
            남음: task x
            PlugManX 60.0 ms, 플러그인(서버의 끄기 작업 포함) 5.0 ms
            PlugManX 처리 시간이 50 ms를 넘었습니다: 60.0 ms""", lines(plan(Op.RELOAD, false), result));
    }

    @Test
    void theResultLineOfEveryOperation() {
        var done = Map.of(Op.LOAD, "불러왔습니다: A 2", Op.UNLOAD, "내렸습니다: A", Op.RELOAD, "다시 불러왔습니다: A 2", Op.RESTART, "다시 시작했습니다: A 2",
            Op.ENABLE, "켰습니다: A", Op.DISABLE, "껐습니다: A");
        var failed = Map.of(Op.LOAD, "불러오지 못했습니다: A", Op.UNLOAD, "내리지 못했습니다: A", Op.RELOAD, "다시 불러오지 못했습니다: A",
            Op.RESTART, "다시 시작하지 못했습니다: A", Op.ENABLE, "켜지 못했습니다: A", Op.DISABLE, "끄지 못했습니다: A");
        for (var op : Op.values()) {
            assertEquals(done.get(op) + "\n함께 처리: B" + TIME, lines(plan(op, false), result(op, Outcome.DONE, Outcome.DONE, false)));
            assertEquals(failed.get(op) + "\n함께 처리: B\n정리 단계에서 실패: A - why\n내리지 못한 플러그인: A" + ". 서버를 다시 시작하세요." + TIME,
                lines(plan(op, false), result(op, Outcome.STUCK, Outcome.UNTOUCHED, false, failure(Step.CLEAN, A))));
        }
    }

    @Test
    void aResidueIsSaidOnce() {
        var failure = new Failure(Step.CLEAN, A, "why", List.of("left", "left"), Optional.empty());
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        outcomes.put(A, Outcome.STUCK);
        var result = new Result(Op.UNLOAD, false, outcomes, List.of(), false, List.of(failure), List.of(), List.of(), List.of("left", "left", "other", "left"),
            List.of(), 0, 0, Instant.EPOCH);
        assertEquals("내리지 못했습니다: A\n함께 처리: B\n정리 단계에서 실패: A - why\n남음: left\n남음: left\n"
            + "내리지 못한 플러그인: A. 서버를 다시 시작하세요.\n남음: other\n남음: left" + TIME, lines(plan(Op.UNLOAD, false), result));
    }

    @Test
    void noRollbackNoFailedRollback() {
        assertEquals("다시 불러오지 못했습니다: A\n함께 처리: B\n이전 작업 끝내기 단계에서 실패: A - why\n내려간 플러그인: A, B" + TIME,
            lines(plan(Op.RELOAD, false), result(Op.RELOAD, Outcome.DOWN, Outcome.DOWN, false, failure(Step.QUIET, A))));
    }

    @Test
    void rollbackLines() {
        assertEquals("A: 새 파일이 실패해 이전 파일로 되돌렸습니다. 새 파일은 plugins 폴더에 그대로 있습니다.\n함께 처리: B\n"
                + "불러오기 단계에서 실패: A - why\n되돌린 플러그인: A, B" + TIME,
            lines(plan(Op.RESTART, false), result(Op.RESTART, Outcome.RESTORED, Outcome.RESTORED, true, failure(Step.LOAD, A))));
        assertEquals("A: 되돌리기도 실패했습니다. 내려간 플러그인: A, B\n함께 처리: B\n되돌리기 단계에서 실패: A - why" + TIME,
            lines(plan(Op.RELOAD, false), result(Op.RELOAD, Outcome.DOWN, Outcome.DOWN, false, failure(Step.ROLLBACK, A))));
        assertEquals("일부를 되돌리지 못했습니다. 되돌린 플러그인: B. 내려간 플러그인: A\n함께 처리: B\n되돌리기 단계에서 실패: A - why" + TIME,
            lines(plan(Op.RELOAD, false), result(Op.RELOAD, Outcome.DOWN, Outcome.RESTORED, false, failure(Step.ROLLBACK, A))));
        assertEquals("켜지 못했습니다: A\n함께 처리: B\n켜기 단계에서 실패: A - why\n내려간 플러그인: A" + TIME,
            lines(plan(Op.ENABLE, false), result(Op.ENABLE, Outcome.DOWN, Outcome.UNTOUCHED, false, failure(Step.ENABLE, A))));
    }

    @Test
    void aLongListIsCountedInTheResultLineAndWholeBelow() {
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        outcomes.put(A, Outcome.DOWN);
        for (var i = 0; i < 12; i++) outcomes.put(new PluginId("P" + i), Outcome.RESTORED);
        var result = new Result(Op.RELOAD, false, outcomes, List.of(), false, List.of(failure(Step.ROLLBACK, A)), List.of(), List.of(), List.of(), List.of(), 0, 0, Instant.EPOCH);
        var lines = lines(plan(Op.RELOAD, false), result);
        assertTrue(lines.startsWith("일부를 되돌리지 못했습니다. 되돌린 플러그인: P0, P1, P2, P3, P4, P5, P6, P7, P8, P9 외 2개. 내려간 플러그인: A"), lines);
        assertTrue(lines.contains("되돌린 플러그인: P0, P1, P2, P3, P4, P5, P6, P7, P8, P9, P10, P11"), lines);
        assertEquals(1, lines.split("내려간 플러그인", -1).length - 1, lines);
    }

    @Test
    void theOperationAsAWholeIsNeverAStar() {
        assertEquals("껐습니다: A\n함께 처리: B\n마무리 단계에서 실패: 끄기 - why" + TIME,
            lines(plan(Op.DISABLE, false), result(Op.DISABLE, Outcome.DONE, Outcome.DONE, false, failure(Step.FINISH, PluginId.OPERATION))));
        assertEquals("다시 불러왔습니다: A 2\n함께 처리: B\n데이터 리로드에 실패했습니다: why" + TIME,
            lines(plan(Op.RELOAD, false), result(Op.RELOAD, Outcome.DONE, Outcome.DONE, false, failure(Step.DATA, PluginId.OPERATION))));
        assertEquals("why", lines(plan(Op.RELOAD, false),
            result(Op.RELOAD, Outcome.UNTOUCHED, Outcome.UNTOUCHED, false, failure(Step.PLAN, PluginId.OPERATION))));
    }

    @Test
    void all() {
        assertEquals("모두 다시 불러왔습니다.\n성공 2, 실패 0, 건너뜀 0, 1.5초" + TIME,
            lines(plan(Op.RELOAD, true), result(Op.RELOAD, Outcome.DONE, Outcome.DONE, false)));
        assertEquals("끄지 못한 플러그인: B\n성공 1, 실패 1, 건너뜀 0, 1.5초\n끄기 단계에서 실패: B - why" + TIME,
            lines(plan(Op.DISABLE, true), result(Op.DISABLE, Outcome.DONE, Outcome.UNTOUCHED, false, failure(Step.DISABLE, B))));
        assertEquals("성공 0, 실패 2, 건너뜀 0, 1.5초\nwhy",
            lines(plan(Op.RELOAD, true), result(Op.RELOAD, Outcome.UNTOUCHED, Outcome.UNTOUCHED, false, failure(Step.PLAN, PluginId.OPERATION))));
        assertEquals("성공 0, 실패 0, 건너뜀 0, 1.5초",
            lines(plan(Op.RELOAD, true), result(Op.RELOAD, Outcome.SKIPPED, Outcome.SKIPPED, false)));
    }
}
