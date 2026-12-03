package kr.hirest.plugman.paper.testkit;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** An event class that a plugin defines; its handler list is created when the class is initialised. */
public class OwnedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }
}
