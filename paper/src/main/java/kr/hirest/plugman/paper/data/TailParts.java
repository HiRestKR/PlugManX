package kr.hirest.plugman.paper.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Steps that all run, also when one before them throws. Main thread. */
final class TailParts {
    private final DataProblem.Texts texts;
    private final List<String> problems = new ArrayList<>();

    TailParts(DataProblem.Texts texts) {
        this.texts = Objects.requireNonNull(texts, "texts");
    }

    /** One step of the server. */
    TailParts step(Runnable part) {
        try {
            part.run();
        } catch (Throwable e) {
            problems.add(texts.apply(DataProblem.FINISHING, List.of(DataProblem.cause(e))));
        }
        return this;
    }

    /** The commands of one plugin. */
    TailParts commands(String plugin, Runnable part) {
        try {
            part.run();
        } catch (Throwable e) {
            problems.add(texts.apply(DataProblem.COMMANDS, List.of(plugin, DataProblem.cause(e))));
        }
        return this;
    }

    /** What failed, in order. */
    List<String> problems() {
        return List.copyOf(problems);
    }
}
