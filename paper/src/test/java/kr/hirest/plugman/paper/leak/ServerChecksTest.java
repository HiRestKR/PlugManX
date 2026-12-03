package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.RedirectModifier;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import kr.hirest.plugman.core.platform.Holder;
import org.bukkit.World;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.management.ObjectName;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The groups that look at command nodes, netty pipelines, worlds, JDBC drivers, logging and JMX. */
class ServerChecksTest {
    private final OwnedWorld world = new OwnedWorld();
    private final TestView view = new TestView();
    private final List<EmbeddedChannel> channels = new ArrayList<>();

    public interface PlainMBean {
        int getValue();
    }

    public static class Plain implements PlainMBean {
        @Override
        public int getValue() {
            return 2;
        }
    }

    @AfterEach
    void drop() throws InterruptedException {
        channels.forEach(EmbeddedChannel::finishAndReleaseAll);
        view.clear();
    }

    private List<Holder> run() {
        return new PaperLeakProbe(view, System::nanoTime, java.time.Duration.ofSeconds(30)).cheap(world.ticket());
    }

    @SuppressWarnings("unchecked")
    private <T> T make(Class<?> fixture) {
        return (T) world.make(fixture);
    }

    @Test
    void rootNodesWithOwnedCodeAreHoldersAndSoAreTheirRedirectTargets() {
        Command<Object> plainCommand = context -> 1;
        view.roots.add(LiteralArgumentBuilder.<Object>literal("plain").executes(plainCommand).build());
        view.roots.add(LiteralArgumentBuilder.<Object>literal("home").executes(this.<Command<Object>>make(Owned.CommandBody.class)).build());
        view.roots.add(LiteralArgumentBuilder.<Object>literal("gated").requires(this.<Predicate<Object>>make(Owned.Requirement.class)).build());
        var real = LiteralArgumentBuilder.<Object>literal("real").executes(this.<Command<Object>>make(Owned.CommandBody.class)).build();
        view.roots.add(LiteralArgumentBuilder.<Object>literal("alias").redirect(real).build());
        var plainTarget = LiteralArgumentBuilder.<Object>literal("target").build();
        view.roots.add(LiteralArgumentBuilder.<Object>literal("fork").fork(plainTarget, this.<RedirectModifier<Object>>make(Owned.Modifier.class)).build());
        view.roots.add(RequiredArgumentBuilder.<Object, String>argument("name", StringArgumentType.word())
            .suggests(this.<SuggestionProvider<Object>>make(Owned.Suggestions.class)).build());
        var holders = run();
        assertEquals(5, holders.size(), holders.toString());
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("command /home") && h.detail().startsWith("its command")));
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("command /gated") && h.detail().startsWith("its requirement")));
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("command /alias") && h.detail().startsWith("redirect target /real: its command")));
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("command /fork") && h.detail().startsWith("its redirect modifier")));
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("command /name") && h.detail().startsWith("its suggestions")));
        assertTrue(holders.stream().noneMatch(h -> h.where().equals("command /plain")));
    }

    @Test
    void nettyHandlersOfAnOwnedClassAreNamedAndNotRemoved() {
        var channel = new EmbeddedChannel();
        channels.add(channel);
        channel.pipeline().addLast("owned-handler", this.<ChannelHandler>make(Owned.ChannelHandler.class));
        channel.pipeline().addLast("plain-handler", new ChannelInboundHandlerAdapter());
        view.pipelines.put("Steve", channel.pipeline());
        var holders = run();
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("netty handler of Steve", holders.getFirst().where());
        assertTrue(holders.getFirst().detail().startsWith("\"owned-handler\" is "));
        assertTrue(channel.pipeline().names().contains("owned-handler"));
    }

    private static org.bukkit.command.PluginCommand pluginCommand(String name, org.bukkit.plugin.Plugin owner) throws ReflectiveOperationException {
        var constructor = org.bukkit.command.PluginCommand.class.getDeclaredConstructor(String.class, org.bukkit.plugin.Plugin.class);
        constructor.setAccessible(true);
        return constructor.newInstance(name, owner);
    }

    @Test
    void bukkitCommandsAreOwnedByClassPluginExecutorOrTabCompleter() throws ReflectiveOperationException {
        var owned = LoaderSet.of(world.ticket());
        var outsider = OwnedWorld.outsider("Other");
        assertNull(CommandChecks.bukkitPart(null, owned));
        assertNull(CommandChecks.bukkitPart(pluginCommand("plain", outsider), owned));
        assertEquals(HolderText.KIND_BUKKIT_COMMAND, CommandChecks.bukkitPart(this.<org.bukkit.command.Command>make(Owned.BukkitCommand.class), owned).kind());
        assertEquals(new CommandChecks.Part(HolderText.KIND_BUKKIT_PLUGIN, "Target"), CommandChecks.bukkitPart(pluginCommand("home", world.plugin("Target")), owned));
        var withExecutor = pluginCommand("exec", outsider);
        withExecutor.setExecutor(this.<org.bukkit.command.CommandExecutor>make(Owned.CommandRunner.class));
        assertEquals(HolderText.KIND_BUKKIT_EXECUTOR, CommandChecks.bukkitPart(withExecutor, owned).kind());
        var withCompleter = pluginCommand("tab", outsider);
        withCompleter.setTabCompleter(this.<org.bukkit.command.TabCompleter>make(Owned.CommandRunner.class));
        assertEquals(HolderText.KIND_BUKKIT_COMPLETER, CommandChecks.bukkitPart(withCompleter, owned).kind());
    }

    private World worldOf(String name, ChunkGenerator generator, BiomeProvider biomes, List<BlockPopulator> populators) {
        return (World) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{World.class}, (p, m, a) -> switch (m.getName()) {
            case "getName" -> name;
            case "getGenerator" -> generator;
            case "getBiomeProvider" -> biomes;
            case "getPopulators" -> populators;
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void generatorsBiomeProvidersAndPopulatorsOfAnOwnedClassAreHolders() {
        view.worlds.add(worldOf("world", null, null, List.of()));
        view.worlds.add(worldOf("arena", make(Owned.Generator.class), make(Owned.Biomes.class), List.of(make(Owned.Populator.class), new BlockPopulator() {
        })));
        var holders = run();
        assertEquals(3, holders.size(), holders.toString());
        assertTrue(holders.stream().allMatch(h -> h.where().equals("world arena")));
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("chunk generator")));
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("biome provider")));
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("populator")));
    }

    @Test
    void appendersHandlersAndBeansOfAnOwnedClassAreHolders() throws Exception {
        view.appenders.add(make(Owned.Appender.class));
        view.handlers.add(make(Owned.LogHandler.class));
        view.handlers.add(new java.util.logging.StreamHandler());
        view.mbeans.registerMBean(world.make(Owned.Bean.class), new ObjectName("plugman.test:type=Owned"));
        view.mbeans.registerMBean(new Plain(), new ObjectName("plugman.test:type=Plain"));
        var holders = new PaperLeakProbe(view, System::nanoTime, java.time.Duration.ofSeconds(30)).deep(world.ticket(), java.time.Duration.ofSeconds(20)).get(60, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(3, holders.size(), holders.toString());
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("Log4j appender " + Owned.Appender.class.getName())));
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("JUL handler")));
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("JMX bean plugman.test:type=Owned")));
    }
}
