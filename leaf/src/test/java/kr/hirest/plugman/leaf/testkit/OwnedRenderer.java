package kr.hirest.plugman.leaf.testkit;

import org.bukkit.entity.Player;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;

/** A map renderer of a plugin. */
public class OwnedRenderer extends MapRenderer {
    @Override
    public boolean isExplorerMap() {
        return false;
    }

    @Override
    public void render(MapView map, MapCanvas canvas, Player player) {
    }
}
