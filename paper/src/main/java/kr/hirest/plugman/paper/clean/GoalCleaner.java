package kr.hirest.plugman.paper.clean;

import com.destroystokyo.paper.entity.ai.PaperCustomGoal;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.EntityInternals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.link.ClassCandidates;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Removes the goals of the target from the goal selectors of mobs. A goal is the target's when its class was defined by
 * the target's loaders, or when it is the server's wrapper around a goal object of the target. One pass per unload: the
 * selectors are listed once, a selector's goals are walked without a copy and copied only when something is found. A
 * target none of whose loaded classes is a goal is skipped before any selector is touched. Removing a running goal stops
 * it, which is plugin code: a selector that throws is guarded per goal, and the goal is then removed from the set
 * directly. Main thread: the engine runs inside a global tick, during which no level ticks (06 A24).
 */
public final class GoalCleaner implements CleanStep {
    private final Supplier<? extends Collection<? extends GoalSelector>> selectors;
    private final Predicate<TargetRef> mayHaveGoals;

    /**
     * @param selectors the goal selectors and target selectors to visit, see {@link #liveSelectors}
     */
    public GoalCleaner(Supplier<? extends Collection<? extends GoalSelector>> selectors) {
        this(selectors, target -> true);
    }

    /**
     * @param mayHaveGoals false when the target cannot have a goal in any selector, see {@link #loadedGoalClass}
     */
    public GoalCleaner(Supplier<? extends Collection<? extends GoalSelector>> selectors, Predicate<TargetRef> mayHaveGoals) {
        this.selectors = Objects.requireNonNull(selectors, "selectors");
        this.mayHaveGoals = Objects.requireNonNull(mayHaveGoals, "mayHaveGoals");
    }

    /**
     * True when any of the target's candidate classes that its loaders already hold is a mob goal (a server goal or the
     * API goal of a plugin). Nothing is loaded.
     */
    static Predicate<TargetRef> loadedGoalClass(Supplier<? extends Collection<String>> names, LoadedClasses loaded) {
        return target -> {
            for (var name : names.get()) {
                for (var loader : target.loaders()) {
                    if (!loaded.canAsk(loader)) continue;
                    var type = loaded.find(loader, name);
                    if (type != null && target.ownsClass(type)
                        && isGoal(type)) return true;
                }
            }
            return false;
        };
    }

    /** A server goal or the API goal of a plugin. */
    private static boolean isGoal(Class<?> type) {
        return Goal.class.isAssignableFrom(type) || com.destroystokyo.paper.entity.ai.Goal.class.isAssignableFrom(type);
    }

    /**
     * Answers, for the class index, whether a class outside a plugin's jar is a mob goal, by loading it without
     * initialising it in the server's own loader. A class that loader cannot see (a library, another plugin, the other
     * mapping) is unknown, which makes the plugin classes below it candidates. Any thread.
     */
    public static ClassCandidates.Outside serverClasses() {
        var loader = MinecraftServer.class.getClassLoader();
        return name -> {
            try {
                return isGoal(Class.forName(name.replace('/', '.'), false, loader)) ? ClassCandidates.Verdict.GOAL : ClassCandidates.Verdict.NOT_GOAL;
            } catch (ClassNotFoundException | LinkageError unknown) {
                return ClassCandidates.Verdict.UNKNOWN;
            }
        };
    }

    /**
     * The cleaner for the running server: every selector of every mob, visited only when the target has a loaded goal
     * class among the candidate names (jar names of the target, no libraries).
     */
    public static GoalCleaner live(EntityInternals entities, kr.hirest.plugman.paper.check.ClassLoaderInternals loaders,
                                   Supplier<? extends Collection<String>> candidateNames) {
        return new GoalCleaner(() -> liveSelectors(entities), loadedGoalClass(candidateNames, LoadedClasses.of(loaders)));
    }

    /** Both selectors of every mob in every loaded level of the running server. */
    public static List<GoalSelector> liveSelectors(EntityInternals entities) {
        var out = new ArrayList<GoalSelector>();
        for (var level : MinecraftServer.getServer().getAllLevels()) {
            for (var entity : level.getAllEntities()) {
                if (entity instanceof Mob mob) {
                    out.add(entities.goalSelector(mob));
                    out.add(mob.targetSelector);
                }
            }
        }
        return out;
    }

    @Override
    public String name() {
        return "mob-goals";
    }

    @Override
    public void run(CleanRun run) {
        var target = run.target();
        if (!mayHaveGoals.test(target)) return;
        var failures = new Failures();
        for (var selector : selectors.get()) {
            failures.attempt(() -> {
                List<Goal> hits = null;
                for (var wrapped : selector.getAvailableGoals()) {
                    var goal = wrapped.getGoal();
                    if (!owned(target, goal)) continue;
                    if (hits == null) hits = new ArrayList<>();
                    hits.add(goal);
                }
                if (hits != null) for (var goal : hits) remove(run, failures, selector, goal);
            });
        }
        failures.rethrow();
    }

    private static void remove(CleanRun run, Failures failures, GoalSelector selector, Goal goal) {
        failures.attempt(() -> {
            try {
                selector.removeGoal(goal);
            } catch (Throwable thrown) {
                selector.getAvailableGoals().removeIf(wrapped -> wrapped.getGoal() == goal);
                failures.record(thrown);
            }
            run.count(MessageKey.CLEAN_MOB_GOALS, 1);
        });
    }

    private static boolean owned(TargetRef target, Object goal) {
        if (target.classOwned(goal)) return true;
        return goal instanceof PaperCustomGoal<?> custom && target.classOwned(custom.getHandle());
    }
}
