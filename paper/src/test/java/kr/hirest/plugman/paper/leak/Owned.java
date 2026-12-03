package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.RedirectModifier;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;

import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Classes that a test lets a throw-away class loader define, so that their objects are owned by that loader only. They
 * are nested and public so that the loader can make them; none touches a private member of another.
 */
public final class Owned {
    private Owned() {
    }

    public static final Class<?>[] ALL = {Listener.class, Executor.class, Runner.class, MessageListener.class, ChannelHandler.class,
        CommandBody.class, Requirement.class, Modifier.class, Suggestions.class, Generator.class, Populator.class, Parker.class, Biomes.class, Hostile.class, BukkitCommand.class, CommandRunner.class, Appender.class,
        LogHandler.class, Bean.class, BeanMBean.class, kr.hirest.plugman.paper.testkit.OwnedThread.class};

    public static class Listener implements org.bukkit.event.Listener {
    }

    public static class Executor implements EventExecutor {
        @Override
        public void execute(org.bukkit.event.Listener listener, Event event) {
        }
    }

    public static class Runner implements Runnable {
        @Override
        public void run() {
        }
    }

    public static class MessageListener implements PluginMessageListener {
        @Override
        public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        }
    }

    public static class ChannelHandler extends ChannelInboundHandlerAdapter {
    }

    public static class CommandBody implements Command<Object> {
        @Override
        public int run(com.mojang.brigadier.context.CommandContext<Object> context) {
            return 0;
        }
    }

    public static class Requirement implements Predicate<Object> {
        @Override
        public boolean test(Object source) {
            return true;
        }
    }

    public static class Modifier implements RedirectModifier<Object> {
        @Override
        public java.util.Collection<Object> apply(com.mojang.brigadier.context.CommandContext<Object> context) {
            return java.util.List.of();
        }
    }

    public static class Suggestions implements SuggestionProvider<Object> {
        @Override
        public java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> getSuggestions(
            com.mojang.brigadier.context.CommandContext<Object> context, com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
            return builder.buildFuture();
        }
    }

    public static class Generator extends ChunkGenerator {
    }

    public static class Populator extends BlockPopulator {
    }

    /** Runs until it is interrupted, as the task of a thread that a plugin forgot. */
    public static class Parker implements Runnable {
        @Override
        public void run() {
            while (!Thread.currentThread().isInterrupted()) java.util.concurrent.locks.LockSupport.park(this);
        }
    }

    public static class Biomes extends org.bukkit.generator.BiomeProvider {
        @Override
        public org.bukkit.block.Biome getBiome(org.bukkit.generator.WorldInfo info, int x, int y, int z) {
            return null;
        }

        @Override
        public java.util.List<org.bukkit.block.Biome> getBiomes(org.bukkit.generator.WorldInfo info) {
            return java.util.List.of();
        }
    }

    public static class BukkitCommand extends org.bukkit.command.Command {
        public BukkitCommand() {
            super("owned");
        }

        @Override
        public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
            return true;
        }
    }

    public static class CommandRunner implements org.bukkit.command.CommandExecutor, org.bukkit.command.TabCompleter {
        @Override
        public java.util.List<String> onTabComplete(org.bukkit.command.CommandSender sender, org.bukkit.command.Command command, String alias, String[] args) {
            return java.util.List.of();
        }

        @Override
        public boolean onCommand(org.bukkit.command.CommandSender sender, org.bukkit.command.Command command, String label, String[] args) {
            return true;
        }
    }

    /** A listener that fails every call a probe must not make: text, hash and equality. */
    public static class Hostile implements org.bukkit.event.Listener {
        @Override
        public String toString() {
            throw new IllegalStateException("toString of a plugin object was called");
        }

        @Override
        public int hashCode() {
            throw new IllegalStateException("hashCode of a plugin object was called");
        }

        @Override
        public boolean equals(Object other) {
            throw new IllegalStateException("equals of a plugin object was called");
        }
    }

    public static class Appender extends AbstractAppender {
        public Appender() {
            super("owned", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public String getName() {
            Graph.Flags.HOSTILE_CALLS.incrementAndGet();
            return super.getName();
        }

        @Override
        public void append(LogEvent event) {
        }
    }

    public static class LogHandler extends Handler {
        @Override
        public void publish(LogRecord record) {
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    public interface BeanMBean {
        int getValue();
    }

    public static class Bean implements BeanMBean {
        @Override
        public int getValue() {
            return 1;
        }
    }
}
