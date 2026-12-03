package kr.hirest.plugman.leaf.testkit;

import org.bukkit.event.HandlerList;

/** An event of a plugin whose static accessor hands out the list of a server event. */
public class DelegatingEvent extends OwnedEvent {
    public static HandlerList getHandlerList() {
        return OwnedEvent.getHandlerList();
    }
}
