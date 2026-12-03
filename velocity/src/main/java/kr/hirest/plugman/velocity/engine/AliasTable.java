package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.command.CommandManager;
import kr.hirest.plugman.velocity.internals.CommandHandles;

import java.util.HashMap;
import java.util.Map;

/** What the proxy's command table looked like: names and identity numbers, no command is held. Engine thread. */
record AliasTable(Map<String, Integer> metas, Map<String, Integer> roots) {
    static AliasTable now(CommandHandles commands, CommandManager manager) {
        var metas = new HashMap<String, Integer>();
        var roots = new HashMap<String, Integer>();
        var read = commands.lock(manager).readLock();
        read.lock();
        try {
            commands.commandMetas(manager).forEach((alias, meta) -> metas.put(alias, System.identityHashCode(meta)));
            for (var node : commands.dispatcher(manager).getRoot().getChildren()) roots.put(node.getName(), System.identityHashCode(node));
        } finally {
            read.unlock();
        }
        return new AliasTable(metas, roots);
    }
}
