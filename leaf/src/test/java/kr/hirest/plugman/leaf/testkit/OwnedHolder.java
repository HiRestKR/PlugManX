package kr.hirest.plugman.leaf.testkit;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** An inventory holder of a plugin. */
public class OwnedHolder implements InventoryHolder {
    @Override
    public Inventory getInventory() {
        return null;
    }
}
