package kr.hirest.plugman.paper.clean;

import bukkit.com.rylinaux.plugman.api.GentleUnload;
import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import kr.hirest.plugman.core.model.MessageKey;
import org.bukkit.plugin.Plugin;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Map;

/**
 * Decision D11: removes the target's entries from the gentle-unload table of {@link PlugManAPI}, which 3.2.1 never did
 * and which kept the plugin and its loader alive. An entry is the target's when its key is the plugin or its callback
 * object was defined by the target's loaders. The table is PlugManX's own private static map; this class reads it with a
 * private lookup, because the public getter returns a copy. Main thread.
 */
public final class GentleUnloads implements CleanStep {
    private static final VarHandle TABLE = table();

    @Override
    public String name() {
        return "gentle-unloads";
    }

    @Override
    @SuppressWarnings("unchecked")
    public void run(CleanRun run) {
        var table = (Map<Plugin, GentleUnload>) TABLE.get();
        var target = run.target();
        var before = table.size();
        table.entrySet().removeIf(entry -> target.owns(entry.getKey()) || target.classOwned(entry.getValue()));
        run.count(MessageKey.CLEAN_GENTLE_UNLOADS, before - table.size());
    }

    private static VarHandle table() {
        try {
            return MethodHandles.privateLookupIn(PlugManAPI.class, MethodHandles.lookup())
                .findStaticVarHandle(PlugManAPI.class, "gentleUnloads", Map.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
