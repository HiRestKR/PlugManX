package kr.hirest.plugman.velocity.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import kr.hirest.plugman.core.command.Actor;
import net.kyori.adventure.text.Component;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Who typed a command on the proxy. Any thread. */
public record VelocityActor(CommandSource source) implements Actor {
    public VelocityActor {
        Objects.requireNonNull(source, "source");
    }

    @Override
    public void send(Component line) {
        source.sendMessage(line);
    }

    @Override
    public boolean has(String permission) {
        return source.hasPermission(permission);
    }

    @Override
    public boolean isConsole() {
        return source instanceof ConsoleCommandSource;
    }

    @Override
    public Optional<UUID> player() {
        return source instanceof Player player ? Optional.of(player.getUniqueId()) : Optional.empty();
    }

    @Override
    public String name() {
        return source instanceof Player player ? player.getUsername() : "CONSOLE";
    }
}
