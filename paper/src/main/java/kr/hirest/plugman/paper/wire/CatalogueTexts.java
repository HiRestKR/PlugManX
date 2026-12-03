package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.engine.EngineProblem;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * The texts of the engine and of the data package, from the message catalogue: key {@code engine.<id>}. A key that the
 * catalogue does not have, or that takes another number of arguments, gives the built-in text. Any thread.
 */
final class CatalogueTexts {
    private final Function<Reason, String> catalogue;

    /**
     * @param catalogue turns a reason into the finished line without colours
     */
    CatalogueTexts(Function<Reason, String> catalogue) {
        this.catalogue = Objects.requireNonNull(catalogue, "catalogue");
    }

    EngineProblem.Texts engine() {
        return (problem, args) -> text(problem.id(), problem.role() ? withRole(args) : args, problem::english);
    }

    DataProblem.Texts data() {
        return (problem, args) -> text(problem.id(), args, problem::english);
    }

    /** The first argument is what a class is for the plugin, for example {@code main class}. */
    private List<String> withRole(List<String> args) {
        var out = new ArrayList<>(args);
        MessageKey.byPath("engine.role." + args.getFirst().replace(' ', '-')).ifPresent(key -> out.set(0, catalogue.apply(Reason.of(key))));
        return out;
    }

    private String text(String id, List<String> args, Function<List<String>, String> builtIn) {
        return MessageKey.byPath("engine." + id).filter(key -> key.argCount() == args.size())
            .map(key -> catalogue.apply(Reason.of(key, args.toArray()))).orElseGet(() -> builtIn.apply(args));
    }
}
