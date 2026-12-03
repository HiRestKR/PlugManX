package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.platform.ScreenSink;
import kr.hirest.plugman.core.ui.Screen;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Remembers the screen every player sees.
 */
public final class FakeScreens implements ScreenSink {
    private final CallLog log;
    private final Map<UUID, Screen> open = new HashMap<>();

    FakeScreens(CallLog log) {
        this.log = log;
    }

    public synchronized Optional<Screen> open(UUID player) {
        return Optional.ofNullable(open.get(player));
    }

    @Override
    public synchronized void show(UUID player, Screen s) {
        log.add("show " + s.getClass().getSimpleName());
        open.put(player, Objects.requireNonNull(s));
    }

    @Override
    public synchronized void close(UUID player) {
        log.add("close " + player);
        open.remove(player);
    }
}
