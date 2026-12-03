package kr.hirest.plugman.paper.testkit;

import org.bukkit.event.HandlerList;

/** An event of a plugin that keeps the list of a server event in a static field of its own. */
public class StoringEvent extends OwnedEvent {
    private static final HandlerList LIST = OwnedEvent.getHandlerList();

    public static HandlerList getHandlerList() {
        return LIST;
    }
}
