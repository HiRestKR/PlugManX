package kr.hirest.plugman.paper.testkit;

import org.bukkit.permissions.Permission;

/** A permission subclass that a plugin defines; its recalculation needs no server. */
public class OwnedPermission extends Permission {
    public OwnedPermission() {
        super("owned.subclass");
    }

    @Override
    public void recalculatePermissibles() {
    }
}
