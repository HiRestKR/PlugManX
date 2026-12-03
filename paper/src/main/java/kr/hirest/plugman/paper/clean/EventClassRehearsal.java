package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.configuration.PluginMeta;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.check.MiscInternals;
import kr.hirest.plugman.paper.engine.TargetRef;

import java.util.List;

/**
 * The two class checks of an unload, done to a class that really is loaded: {@link RehearsalEvent} of PlugManX's own loader
 * stands for the event class of a plugin, so that asking the loader, the reflection of the handler list and its removal from
 * the server's table are linked and compiled before the first plugin needs them. The server's table is the real one, and the
 * list of the rehearsal event leaves it again in the same run, so that nothing stays behind. Only the two handler list steps
 * see PlugManX's loader. Main thread.
 */
public final class EventClassRehearsal {
    private EventClassRehearsal() {
    }

    /**
     * @param meta of a plugin that is not loaded
     * @return true when the rehearsal event's list was found and taken out of the table
     * @throws IllegalStateException a step failed
     */
    public static boolean run(PluginMeta meta, Internals in) {
        return run(meta, in.misc(), LoadedClasses.of(in.classLoaders()));
    }

    static boolean run(PluginMeta meta, MiscInternals misc, LoadedClasses loaded) {
        var own = RehearsalEvent.class.getClassLoader();
        var target = new TargetRef(meta, null, List.of(own));
        var names = List.of(RehearsalEvent.class.getName());
        var lists = new HandlerListCleaner(misc, loaded, () -> names);
        var report = new Cleaner(List.of(lists.collect(), lists.remove()), reason -> "").run(target);
        for (var failure : report.failures()) throw new IllegalStateException(failure.message());
        GoalCleaner.loadedGoalClass(() -> names, loaded).test(target);
        return report.counts().stream().anyMatch(count -> count.count() > 0);
    }
}
