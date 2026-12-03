package kr.hirest.plugman.paper.data;

import io.papermc.paper.event.server.ServerResourcesReloadedEvent;
import kr.hirest.plugman.paper.check.CommandInternals;
import kr.hirest.plugman.paper.check.PackInternals;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.PackRepository;
import org.bukkit.craftbukkit.block.data.CraftBlockData;
import org.bukkit.craftbukkit.help.SimpleHelpMap;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** The running server. The reload is the one of the stock reload command. Main thread. */
final class LiveDataServer implements DataServer {
    private static final ServerResourcesReloadedEvent.Cause CAUSE = ServerResourcesReloadedEvent.Cause.PLUGIN;

    private final LiveRegistrar registrar;
    private final PackInternals internals;
    private final DataProblem.Texts texts;

    LiveDataServer(CommandInternals commands, PackInternals internals, LifecycleHandlers handlers, DataProblem.Texts texts) {
        registrar = new LiveRegistrar(commands, handlers, () -> server().getCommands());
        this.internals = Objects.requireNonNull(internals, "internals");
        this.texts = Objects.requireNonNull(texts, "texts");
    }

    private static MinecraftServer server() {
        return MinecraftServer.getServer();
    }

    @Override
    public Object commands() {
        return server().getCommands();
    }

    @Override
    public boolean registrarUsesLiveCommands() {
        return registrar.usesLiveCommands();
    }

    @Override
    public Object registrar() {
        return registrar.state();
    }

    @Override
    public void repair(Object state) {
        registrar.repair((LiveRegistrar.State) state);
    }

    @Override
    public void validity(Object state) {
        registrar.validity((LiveRegistrar.State) state);
    }

    @Override
    public Collection<String> selected() {
        return List.copyOf(server().getPackRepository().getSelectedIds());
    }

    @Override
    public List<String> discover() {
        return discover(server().getPackRepository(), server().getWorldData().getDataConfiguration().dataPacks().getDisabled());
    }

    /** As the stock reload command: what is selected, then every pack that is new and not disabled. */
    static List<String> discover(PackRepository packs, Collection<String> disabled) {
        var ids = new ArrayList<>(packs.getSelectedIds());
        packs.reload(true);
        for (var id : packs.getAvailableIds()) if (!disabled.contains(id) && !ids.contains(id)) ids.add(id);
        return ids;
    }

    @Override
    public void select(Collection<String> packs) {
        server().getPackRepository().setSelected(packs, false);
    }

    /**
     * On the main thread the server would wait inside the call, and an exception out of that wait would lose the future
     * although the reload goes on. From another thread the call only starts the reload.
     */
    @Override
    public CompletableFuture<Void> reload(Collection<String> packs) {
        return CompletableFuture.supplyAsync(() -> server().reloadResources(packs, CAUSE),
            start -> Thread.ofPlatform().daemon().name("PlugManX data reload").start(start)).join();
    }

    @Override
    public void await(CompletableFuture<?> reload) {
        server().managedBlock(reload::isDone);
    }

    /** The steps of the server's reload after the new resources are in place, in its order; each may run twice. */
    @Override
    public List<String> finishFailedTail() {
        var server = server();
        var tail = new TailParts(texts);
        var managers = internals.managers(server);
        managers.ifPresent(m -> tail.step(m::updateComponentsAndStaticRegistryTags));
        tail.step(() -> server.getRecipeManager().finalizeRecipeLoading(server.getWorldData().enabledFeatures()))
            .step(() -> server.getPlayerList().reloadResources());
        managers.ifPresent(m -> tail.step(() -> server.getFunctions().replaceLibrary(m.getFunctionLibrary())));
        tail.step(() -> server.getStructureTemplateManager().onResourceManagerReload(server.getResourceManager()))
            .step(CraftBlockData::reloadCache);
        var owners = new ArrayList<Plugin>();
        tail.step(() -> owners.addAll(registrar.ownersWithoutCommands()));
        for (var owner : owners) tail.commands(owner.getName(), () -> registrar.fire(owner));
        return tail.step(() -> {
            var help = (SimpleHelpMap) server.server.getHelpMap();
            help.clear();
            help.initializeGeneralTopics();
            help.initializeCommands();
        }).step(() -> new ServerResourcesReloadedEvent(CAUSE).callEvent()).problems();
    }
}
