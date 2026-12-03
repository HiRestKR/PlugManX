package kr.hirest.plugman.velocity.tree;

import com.mojang.brigadier.tree.RootCommandNode;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.network.ProtocolVersion;
import kr.hirest.plugman.velocity.internals.CommandHandles;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** A command list as packed bytes, through the proxy's own packet, so that no node and no plugin class is kept. Any thread. */
final class TreeCodec {
    private final CommandHandles commands;

    TreeCodec(CommandHandles commands) {
        this.commands = commands;
    }

    byte[] pack(RootCommandNode<CommandSource> root, ProtocolVersion version) throws IOException {
        var packet = packet(root);
        var buffer = commands.newBuffer();
        commands.encode(packet, buffer, commands.clientbound(), version);
        var bytes = new ByteArrayOutputStream();
        try (var out = new DeflaterOutputStream(bytes, new Deflater(Deflater.BEST_SPEED))) {
            out.write(commands.bytes(buffer));
        }
        return bytes.toByteArray();
    }

    RootCommandNode<CommandSource> unpack(byte[] packed, ProtocolVersion version) throws IOException {
        byte[] bytes;
        try (var in = new InflaterInputStream(new ByteArrayInputStream(packed))) {
            bytes = in.readAllBytes();
        }
        var packet = commands.newAvailableCommands();
        commands.decode(packet, commands.buffer(bytes), commands.clientbound(), version);
        return commands.rootNode(packet);
    }

    /** The packet that gives a client this list. */
    Object packet(RootCommandNode<CommandSource> root) {
        var packet = commands.newAvailableCommands();
        commands.setRootNode(packet, root);
        return packet;
    }
}
