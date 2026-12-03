package kr.hirest.plugman.paper.testkit;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** An inventory holder of a plugin. */
public class OwnedHolder implements InventoryHolder {
    @Override
    public Inventory getInventory() {
        return null;
    }
}
