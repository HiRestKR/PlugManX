package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.tree.LiteralCommandNode;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.locks.LockSupport;

/**
 * Classes of a plugin that is not the one being unloaded. Each overrides a method that the probe must not call and counts
 * the calls in {@link Graph.Flags#HOSTILE_CALLS}.
 */
public final class Foreign {
    private Foreign() {
    }

    public static final Class<?>[] ALL = {Parked.class, Identified.class, Node.class};

    public static class Parked extends Thread {
        public Parked() {
            setDaemon(true);
        }

        @Override
        public void run() {
            while (!isInterrupted()) LockSupport.park(this);
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            Graph.Flags.HOSTILE_CALLS.incrementAndGet();
            return super.getStackTrace();
        }

        @Override
        public ClassLoader getContextClassLoader() {
            Graph.Flags.HOSTILE_CALLS.incrementAndGet();
            return super.getContextClassLoader();
        }
    }

    public static class Identified extends org.bukkit.command.Command implements PluginIdentifiableCommand {
        public Identified() {
            super("foreign");
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return true;
        }

        @Override
        public Plugin getPlugin() {
            Graph.Flags.HOSTILE_CALLS.incrementAndGet();
            return null;
        }
    }

    public static class Node extends LiteralCommandNode<Object> {
        public Node() {
            super("foreign", null, source -> true, null, null, false);
        }

        @Override
        public com.mojang.brigadier.Command<Object> getCommand() {
            Graph.Flags.HOSTILE_CALLS.incrementAndGet();
            return null;
        }

        @Override
        public java.util.function.Predicate<Object> getRequirement() {
            Graph.Flags.HOSTILE_CALLS.incrementAndGet();
            return null;
        }
    }
}
