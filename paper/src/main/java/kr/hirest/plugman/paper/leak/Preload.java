package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.tree.ArgumentCommandNode;
import io.netty.channel.ChannelPipeline;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.apache.logging.log4j.core.Appender;
import org.bukkit.command.PluginCommand;

import java.lang.invoke.MethodHandles;

/**
 * Loads and links the probe's classes, and the server classes that its checks name, so that the first real call on the
 * main thread does not spend its budget on class loading. Runs on a thread of its own and touches no server data.
 */
final class Preload {
    private Preload() {
    }

    /** @param failed told when loading fails, on the preload thread */
    static Thread start(Thread.UncaughtExceptionHandler failed) {
        return Thread.ofPlatform().name("PlugManX-leak-preload").daemon().priority(Thread.MIN_PRIORITY).uncaughtExceptionHandler(failed).start(Preload::load);
    }

    private static void load() {
        var named = new Class<?>[]{HolderText.class, Scan.class, Group.class, LoaderSet.class, Names.class, CheapGroups.class, ThreadChecks.class,
            ListenerChecks.class, ServiceChecks.class, ConnectionChecks.class, CommandChecks.class, WorldChecks.class, JvmChecks.class,
            LiveServerView.class, GraphWalk.class, ObjectTable.class, Containers.class, ClassKinds.class, FieldCache.class, Labels.class,
            DeepSearch.class, FirstSight.class,
            ChannelPipeline.class, BukkitCommandNode.class, ArgumentCommandNode.class, PluginCommand.class, Appender.class, ScheduledTask.class};
        var lookup = MethodHandles.lookup();
        for (var type : named) {
            if (!type.getPackageName().equals(Preload.class.getPackageName())) continue;
            try {
                lookup.ensureInitialized(type);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("cannot preload " + type.getName(), e);
            }
        }
    }
}
