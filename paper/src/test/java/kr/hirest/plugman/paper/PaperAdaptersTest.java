package kr.hirest.plugman.paper;

import bukkit.com.rylinaux.plugman.api.GentleUnload;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperAdaptersTest {
    private final List<Component> sent = new ArrayList<>();
    private final UUID uuid = UUID.randomUUID();

    @SuppressWarnings("unchecked")
    private <T extends CommandSender> T sender(Class<T> type, String... permissions) {
        return (T) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> switch (method.getName()) {
            case "hasPermission" -> List.of(permissions).contains(args[0]);
            case "sendMessage" -> {
                sent.add((Component) args[0]);
                yield null;
            }
            case "getUniqueId" -> uuid;
            case "getName" -> "someone";
            default -> throw new UnsupportedOperationException(method.toString());
        });
    }

    @Test
    void aSenderIsWhatItIs() {
        var player = new SenderActor(sender(Player.class, "plugman.list"));
        assertEquals(Optional.of(uuid), player.player());
        assertFalse(player.isConsole());
        assertTrue(player.has("plugman.list"));
        assertFalse(player.has("plugman.load"));
        assertEquals("someone", player.name());
        player.send(Component.text("x"));
        assertEquals(List.of(Component.text("x")), sent);
        for (var type : List.of(ConsoleCommandSender.class, RemoteConsoleCommandSender.class)) {
            var console = new SenderActor(sender(type));
            assertTrue(console.isConsole());
            assertTrue(console.player().isEmpty());
        }
    }

    @Test
    void theRootCommandIsHiddenWithoutHelpAndSilentWithoutCore() {
        var command = new RootCommand(Optional::empty);
        assertTrue(command.canUse(sender(Player.class, "plugman.help")));
        assertTrue(command.canUse(sender(Player.class, "plugman.admin")));
        assertFalse(command.canUse(sender(Player.class, "plugman.list")));
        assertTrue(command.canUse(sender(ConsoleCommandSender.class)));
        var source = (CommandSourceStack) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CommandSourceStack.class},
            (proxy, method, args) -> method.getName().equals("getSender") ? sender(ConsoleCommandSender.class) : null);
        command.execute(source, new String[]{"list"});
        assertEquals(List.of(), List.copyOf(command.suggest(source, new String[0])));
        assertEquals(List.of(), sent);
        assertEquals("plugman", RootCommand.LABEL);
        assertEquals(List.of("plm"), RootCommand.ALIASES);
    }

    @Test
    void aPluginInTheGentleTableIsAskedAndMayRefuse() {
        var table = new HashMap<Plugin, GentleUnload>();
        var hooks = new PaperHooks(() -> table);
        var id = new PluginId("shop");
        assertTrue(hooks.askUnload(id).isEmpty());
        var asked = new int[1];
        table.put(FakePlugins.plugin("Shop"), () -> {
            asked[0]++;
            return asked[0] > 1;
        });
        table.put(FakePlugins.plugin("Other"), () -> {
            throw new AssertionError("only the one that is unloaded is asked");
        });
        assertEquals(MessageKey.UNLOAD_GENTLE_FAILED, hooks.askUnload(id).orElseThrow().key());
        assertTrue(hooks.askUnload(id).isEmpty());
        assertEquals(2, asked[0]);
    }

    @Test
    void withoutServerInternalsNothingIsChanged() throws Exception {
        var parts = new ClosedParts(Instant.EPOCH);
        var engine = parts.engine();
        var options = new OpOptions(false, false, DependentsMode.LINKED);
        var prepare = assertThrows(ExecutionException.class, () -> engine.prepare(Path.of("x.jar"), options).get());
        assertEquals(Left.INTACT, assertInstanceOf(EngineException.class, prepare.getCause()).left());
        assertEquals(Left.INTACT, assertThrows(EngineException.class, () -> engine.unload(new PluginId("A"), null)).left());
        assertEquals(Left.INTACT, assertThrows(EngineException.class, () -> engine.disable(new PluginId("A"), null)).left());
        assertThrows(IllegalStateException.class, () -> engine.load(null, options, null));
        assertThrows(ExecutionException.class, () -> engine.dataReload(null).get());
        assertEquals(0, engine.finishOperation(null).resent());
        assertThrows(IOException.class, () -> parts.inspector().descriptor(Path.of("x.jar")));
        assertTrue(parts.linkage().users(null, null, List.of()).get().users().isEmpty());
        assertTrue(parts.leakProbe().cheap(null).isEmpty());
        assertEquals(Instant.EPOCH, parts.loadedAt(new PluginId("A")));
        assertTrue(parts.listeners().isEmpty());
        parts.close();
        parts.close();
    }
}
