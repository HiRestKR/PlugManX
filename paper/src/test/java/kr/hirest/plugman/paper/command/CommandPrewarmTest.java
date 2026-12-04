package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import kr.hirest.plugman.paper.engine.EmptyTarget;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The command pre-warm is big, repeatable, and has nothing to do with a server. */
class CommandPrewarmTest {
    private static final long LONG = 60_000_000_000L;

    @Test
    void itRunsTheRoundsItIsGivenAndTheFillerIsAsBigAsAServersTree() {
        var prewarm = new CommandPrewarm();
        assertEquals(0, prewarm.fillerNodes());
        assertEquals(3, prewarm.run(EmptyTarget.make().meta(), 3, LONG, () -> false));
        assertTrue(prewarm.fillerNodes() > 4000, "nodes: " + prewarm.fillerNodes());
        assertEquals(0, prewarm.run(EmptyTarget.make().meta(), 5, LONG, () -> true));
        assertEquals(0, prewarm.run(EmptyTarget.make().meta(), 5, 0, () -> false));
    }

    @Test
    void theNodesOfOthersAreNeverWrittenToAndEveryRoundTakesTheTargetOutAndPutsItIn() {
        var filler = RehearsalFiller.make();
        var meta = EmptyTarget.make().meta();
        var before = fingerprint(filler);
        for (var i = 0; i < 3; i++) {
            var gone = CommandRehearsal.run(meta, filler);
            assertTrue(gone.containsAll(List.of("rehearsal:tp", "heal", "rehearsal:heal", "home", "rehearsal:home", "kit", "rehearsal-api", "rehearsal-alias")), gone.toString());
            assertTrue(gone.stream().noneMatch(label -> label.startsWith("v") || label.startsWith("minecraft:v") || label.startsWith("f") || label.startsWith("filler")),
                "nothing of the filler is taken out: " + gone);
        }
        assertEquals(before, fingerprint(filler));
    }

    /** The server object of the Bukkit class is the one thing a warm-up on another thread must never find. */
    @Test
    void itTouchesNothingOfTheServerAndNeedsNoMainThread() throws Exception {
        var calls = new ArrayList<String>();
        var server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class}, (proxy, method, args) -> {
            calls.add(method.getName());
            throw new IllegalStateException("the server was asked: " + method.getName());
        });
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        var before = field.get(null);
        var failure = new AtomicReference<Throwable>();
        var done = new AtomicInteger();
        var thread = new Thread(() -> {
            try {
                done.set(new CommandPrewarm().run(EmptyTarget.make().meta(), 2, LONG, () -> false));
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "not-the-main-thread");
        field.set(null, server);
        try {
            thread.start();
            thread.join();
        } finally {
            field.set(null, before);
        }
        assertNull(failure.get(), () -> String.valueOf(failure.get()));
        assertEquals(List.of(), calls);
        assertEquals(2, done.get());
        assertNull(before, "no other test leaves a server behind");
    }

    private static List<Object> fingerprint(RehearsalFiller filler) {
        var out = new ArrayList<>();
        var seen = new IdentityHashMap<CommandNode<?>, Boolean>();
        var queue = new ArrayList<CommandNode<?>>();
        var root = new com.mojang.brigadier.tree.RootCommandNode<CommandSourceStack>();
        filler.addTo(root, new java.util.HashMap<>());
        queue.addAll(root.getChildren());
        while (!queue.isEmpty()) {
            var node = queue.removeLast();
            if (seen.put(node, true) != null) continue;
            out.add(List.of(System.identityHashCode(node), String.valueOf(System.identityHashCode(node.getCommand())), node.getChildren().size()));
            queue.addAll(node.getChildren());
        }
        out.add(Map.of("size", seen.size()));
        return out.stream().sorted((a, b) -> a.toString().compareTo(b.toString())).toList();
    }
}
