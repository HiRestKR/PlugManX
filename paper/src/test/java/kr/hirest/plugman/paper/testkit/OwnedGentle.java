package kr.hirest.plugman.paper.testkit;

import bukkit.com.rylinaux.plugman.api.GentleUnload;

/** A gentle-unload callback of a plugin. */
public class OwnedGentle implements GentleUnload {
    @Override
    public boolean askingForGentleUnload() {
        return false;
    }
}
