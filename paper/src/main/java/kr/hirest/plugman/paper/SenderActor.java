package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.command.Actor;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A command sender as core sees it. The remote console counts as the console; answers that come after its command has
 * returned are lost, because the server closes the reply then. Any thread.
 */
record SenderActor(CommandSender sender) implements Actor {
    SenderActor {
        Objects.requireNonNull(sender, "sender");
    }

    @Override
    public void send(Component line) {
        sender.sendMessage(line);
    }

    @Override
    public boolean has(String permission) {
        return sender.hasPermission(permission);
    }

    @Override
    public boolean isConsole() {
        return sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender;
    }

    @Override
    public Optional<UUID> player() {
        return sender instanceof Player player ? Optional.of(player.getUniqueId()) : Optional.empty();
    }

    @Override
    public String name() {
        return sender.getName();
    }
}
