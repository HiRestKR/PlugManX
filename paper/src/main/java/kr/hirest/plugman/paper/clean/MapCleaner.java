package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.bukkit.map.MapView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Removes map renderers whose class belongs to the target from the maps the server holds. Main thread. */
public final class MapCleaner implements CleanStep {
    private final Supplier<? extends Collection<? extends MapView>> views;

    public MapCleaner(Supplier<? extends Collection<? extends MapView>> views) {
        this.views = Objects.requireNonNull(views, "views");
    }

    /**
     * The views of every map in the server's saved data cache. Maps live in the server-level storage
     * ({@code MinecraftServer.getDataStorage()}), not in the one of a dimension; maps that are not loaded have no renderer
     * of a plugin.
     */
    public static List<MapView> liveViews() {
        return viewsOf(MinecraftServer.getServer().getDataStorage().cache.values());
    }

    /** The map views among the cached saved data, whether the cache holds the data or an {@code Optional} of it. */
    static List<MapView> viewsOf(Collection<?> cached) {
        var out = new ArrayList<MapView>();
        for (Object value : cached) {
            Object saved = value instanceof Optional<?> optional ? optional.orElse(null) : value;
            if (saved instanceof MapItemSavedData data && data.mapView != null) out.add(data.mapView);
        }
        return out;
    }

    @Override
    public String name() {
        return "map-renderers";
    }

    @Override
    public void run(CleanRun run) {
        var failures = new Failures();
        for (var view : views.get()) {
            failures.attempt(() -> {
                for (var renderer : List.copyOf(view.getRenderers())) {
                    if (run.target().classOwned(renderer) && view.removeRenderer(renderer)) run.count(MessageKey.CLEAN_MAP_RENDERERS, 1);
                }
            });
        }
        failures.rethrow();
    }
}
