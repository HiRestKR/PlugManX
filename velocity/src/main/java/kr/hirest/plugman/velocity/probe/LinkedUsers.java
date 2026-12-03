package kr.hirest.plugman.velocity.probe;

import kr.hirest.plugman.core.platform.Holder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Plugins that use a class of the old one. The JVM keeps such a class and its loader alive for as long as the user lives,
 * and no field shows it: the user's loader has the class on record. Nothing is loaded. Off the engine thread.
 */
final class LinkedUsers {
    private LinkedUsers() {
    }

    /** One holder per user, with the first class found. */
    static List<Holder> find(Map<String, ClassLoader> plugins, LoaderSet owned, Set<String> names, LoadedClasses loaded, Pacer pacer, BooleanSupplier timeUp) {
        var found = new ArrayList<Holder>();
        for (var plugin : plugins.entrySet()) {
            if (owned.owns(plugin.getValue())) continue;
            for (var name : names) {
                if (timeUp.getAsBoolean() || !pacer.step()) return found;
                if (!owned.ownsClass(loaded.find(plugin.getValue(), name))) continue;
                found.add(HolderText.LINKED.holder(true, plugin.getKey(), name));
                break;
            }
        }
        return found;
    }
}
