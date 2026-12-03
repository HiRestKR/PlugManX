package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.ui.Screen;

import java.util.UUID;

/**
 * Shows dialog screens on Leaf and Paper. Any thread: the implementation hops. Does nothing when the player is not online.
 */
public interface ScreenSink {
    void show(UUID player, Screen s);

    void close(UUID player);
}
