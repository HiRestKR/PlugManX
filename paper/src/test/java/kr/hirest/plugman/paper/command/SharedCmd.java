package kr.hirest.plugman.paper.command;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;

/** A plugin.yml command of a class that no plugin defines, like the server's own PluginCommand. */
final class SharedCmd extends Command implements PluginIdentifiableCommand {
    private final Plugin plugin;

    SharedCmd(String name, Plugin plugin) {
        super(name, "d", "/" + name, new ArrayList<>());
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
