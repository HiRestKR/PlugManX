package kr.hirest.plugman.velocity.internals;

import com.mojang.brigadier.tree.RootCommandNode;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.RawCommand;
import com.velocitypowered.api.command.SimpleCommand;

import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The optional self-check of the owner test for commands without a plugin: the proxy's own simple and raw command
 * registrars build a node for a probe command on a private root node (nothing is registered in the proxy), and the values
 * captured by that node's command must contain the probe. When this fails or the registrars cannot be used, such commands
 * are never attributed to a plugin and the unload reports them. Any thread; reads only.
 */
public final class CapturedCheck {
    private static final String ALIAS = "plugmanxprobe";

    private CapturedCheck() {
    }

    /** Empty when the captured values can be read for both registrars, otherwise what failed. */
    public static Optional<String> problem(VelocityInternals internals) {
        var commands = internals.commands();
        try {
            var simple = prove("simple", (SimpleCommand) invocation -> {
            }, commands, true);
            if (simple.isPresent()) return simple;
            return prove("raw", (RawCommand) invocation -> {
            }, commands, false);
        } catch (MissingInternalException missing) {
            return Optional.of(missing.getMessage());
        } catch (RuntimeException | LinkageError broken) {
            return Optional.of("probe command: " + broken);
        }
    }

    private static Optional<String> prove(String kind, Object command, CommandHandles commands, boolean simple) {
        var root = new RootCommandNode<CommandSource>();
        var registrar = simple ? commands.newSimpleRegistrar(root, new ReentrantLock()) : commands.newRawRegistrar(root, new ReentrantLock());
        var meta = commands.newMetaBuilder(ALIAS).build();
        if (simple) commands.registerSimple(registrar, meta, command);
        else commands.registerRaw(registrar, meta, command);
        var node = root.getChild(ALIAS);
        if (node == null || node.getCommand() == null) return Optional.of(kind + ": the registrar made no node for the probe command");
        var values = CapturedValues.read(node.getCommand());
        if (values.isEmpty()) return Optional.of(kind + ": the values captured by the command of a node cannot be read");
        for (var value : values.get()) {
            if (value == command) return Optional.empty();
        }
        return Optional.of(kind + ": the probe command is not among the values captured by its node");
    }
}
