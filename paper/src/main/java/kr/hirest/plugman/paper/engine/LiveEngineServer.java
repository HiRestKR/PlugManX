package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.manager.PaperPluginManagerImpl;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.PluginJars;
import kr.hirest.plugman.paper.check.PluginLists;
import kr.hirest.plugman.paper.check.SchedulerInternals;
import kr.hirest.plugman.paper.clean.PermissionCleaner;
import kr.hirest.plugman.paper.clean.RecipeRefresh;
import kr.hirest.plugman.paper.clean.ResidualDisable;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Objects;

/** {@link EngineServer} of the running server. Main thread. */
final class LiveEngineServer implements EngineServer {
    private final PluginLists lists;
    private final SchedulerInternals schedulers;
    private final RecipeRefresh recipes;

    LiveEngineServer(PluginLists lists, SchedulerInternals schedulers, RecipeRefresh recipes) {
        this.lists = Objects.requireNonNull(lists, "lists");
        this.schedulers = Objects.requireNonNull(schedulers, "schedulers");
        this.recipes = Objects.requireNonNull(recipes, "recipes");
    }

    @Override
    public Plugin find(PluginId id) {
        for (var plugin : lists.plugins()) if (new PluginId(plugin.getName()).equals(id)) return plugin;
        return null;
    }

    @Override
    public boolean listed(Plugin plugin) {
        for (var listed : lists.plugins()) if (listed == plugin) return true;
        return false;
    }

    @Override
    public Path jar(Plugin plugin) {
        return PluginJars.of(plugin).orElseThrow(() -> new IllegalStateException(plugin.getName() + " has no jar"));
    }

    @Override
    public Collection<Path> runningJars() {
        var out = new ArrayList<Path>();
        for (var plugin : lists.plugins()) PluginJars.of(plugin).ifPresent(out::add);
        return out;
    }

    @Override
    public void disable(Plugin plugin) {
        PaperPluginManagerImpl.getInstance().disablePlugin(plugin);
    }

    @Override
    public void disableDirectly(Plugin plugin) {
        if (plugin instanceof JavaPlugin java) java.setEnabled(false);
    }

    @Override
    public void recalculatePermissions() {
        PermissionCleaner.recalculateDefaults(Bukkit.getPluginManager());
    }

    @Override
    public void releaseScheduler() {
        ResidualDisable.releaseHead(Bukkit.getScheduler(), schedulers);
    }

    @Override
    public void refreshRecipes() {
        recipes.finish();
    }
}
