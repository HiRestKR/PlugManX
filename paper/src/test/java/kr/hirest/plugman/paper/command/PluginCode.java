package kr.hirest.plugman.paper.command;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.function.Predicate;

/**
 * Stands for the code of one simulated plugin. {@link Sim} defines this class (and its nested classes) once per plugin in
 * a loader of its own, so that every object made here is class-owned by exactly that plugin, as in a real server.
 */
public final class PluginCode {
    private PluginCode() {
    }

    /** A plugin.yml style command. */
    public static final class Cmd extends Command implements PluginIdentifiableCommand {
        private final Plugin plugin;

        Cmd(String name, Plugin plugin, List<String> aliases) {
            super(name, "d", "/" + name, new java.util.ArrayList<>(aliases));
            this.plugin = plugin;
        }

        @Override
        public Plugin getPlugin() {
            return plugin;
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return true;
        }
    }

    /** A command that only its class says whose it is. */
    public static final class Plain extends Command {
        Plain(String name) {
            super(name);
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return true;
        }
    }

    /** A help topic of a plugin's own class. */
    public static final class Topic extends org.bukkit.help.HelpTopic {
        Topic(String name) {
            this.name = name;
            this.shortText = "short";
            this.fullText = "full";
        }

        @Override
        public boolean canSee(CommandSender sender) {
            return true;
        }
    }

    public static org.bukkit.help.HelpTopic topic(String name) {
        return new Topic(name);
    }

    public static org.bukkit.help.HelpTopicFactory<Command> factory() {
        return command -> null;
    }

    public static Command bukkit(String name, Plugin plugin, List<String> aliases) {
        return new Cmd(name, plugin, aliases);
    }

    public static Command plain(String name) {
        return new Plain(name);
    }

    public static com.mojang.brigadier.Command<Object> executes() {
        return context -> 1;
    }

    public static Predicate<Object> requires() {
        return source -> true;
    }

    public static com.mojang.brigadier.RedirectModifier<Object> modifier() {
        return context -> java.util.List.of();
    }
}
