package kr.hirest.plugman.paper.clean;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** An event class of PlugManX's own, with a handler list of its own, that {@link EventClassRehearsal} lets the cleaner find. */
final class RehearsalEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
