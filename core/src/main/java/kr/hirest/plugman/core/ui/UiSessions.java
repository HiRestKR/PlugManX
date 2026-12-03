package kr.hirest.plugman.core.ui;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What every player sees, by UUID: strings, numbers, plans and finished texts only. Any thread; every method is one step.
 */
final class UiSessions {
    static final Duration IDLE = Duration.ofMinutes(15);
    /**
     * A second click on a screen that was just clicked is a double click this long; after that the player evidently sees
     * no answer and gets a new screen.
     */
    static final Duration DOUBLE_CLICK = Duration.ofSeconds(2);

    /**
     * @param serial of the screen; after its click a number no screen has, until the answer is shown
     * @param screen empty when the server closed it; the session is kept for late clicks
     */
    record Session(long serial, List<UiAction> actions, int page, String query, Optional<Screen> screen, long clicked,
                   Instant clickedAt, Instant touched) {
    }

    /**
     * What a click means.
     */
    sealed interface Click {
        /**
         * @param token the serial of the session until the answer is shown
         */
        record Fresh(UiAction action, long token) implements Click {
        }

        record Again() implements Click {
        }

        record Stale() implements Click {
        }
    }

    private final InstantSource clock;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private long last;

    /**
     * Serials start at the time, so a screen of a PlugManX that ended never fits a later one.
     */
    UiSessions(InstantSource clock) {
        this.clock = clock;
        last = clock.millis() << 10;
    }

    synchronized long next() {
        return ++last;
    }

    /**
     * The first click uses the serial up.
     */
    synchronized Click take(UUID player, long serial, int index) {
        var session = sessions.get(player);
        if (session == null) return new Click.Stale();
        var now = clock.instant();
        if (serial == session.clicked && now.isBefore(session.clickedAt.plus(DOUBLE_CLICK))) return new Click.Again();
        if (serial != session.serial || index < 0 || index >= session.actions.size()) return new Click.Stale();
        var token = ++last;
        sessions.put(player, new Session(token, List.of(), session.page, session.query, session.screen, serial, now, now));
        return new Click.Fresh(session.actions.get(index), token);
    }

    /**
     * The screen is being shown.
     */
    synchronized void put(UUID player, Screen screen, int page, String query) {
        var before = sessions.get(player);
        var now = clock.instant();
        sessions.put(player, new Session(screen.serial(), screen.buttons().stream().map(UiButton::action).toList(), page, query,
            Optional.of(screen), before == null ? 0 : before.clicked, before == null ? now : before.clickedAt, now));
    }

    synchronized Optional<Session> of(UUID player) {
        return Optional.ofNullable(sessions.get(player));
    }

    synchronized boolean at(UUID player, long serial) {
        var session = sessions.get(player);
        return session != null && session.serial == serial;
    }

    /**
     * The screen was closed; the second half of a double click on its button still counts as that.
     */
    synchronized void end(UUID player) {
        sessions.computeIfPresent(player, (id, session) -> new Session(++last, List.of(), 0, "", Optional.empty(), session.clicked,
            session.clickedAt, clock.instant()));
    }

    synchronized void remove(UUID player) {
        sessions.remove(player);
    }

    /**
     * Removes every session.
     *
     * @return the players with a screen
     */
    synchronized List<UUID> clear() {
        var open = sessions.entrySet().stream().filter(entry -> entry.getValue().screen.isPresent()).map(Map.Entry::getKey).toList();
        sessions.clear();
        return open;
    }

    /**
     * Removes what was not touched for too long.
     *
     * @return the players with a screen among them
     */
    synchronized List<UUID> expire() {
        var old = new ArrayList<UUID>();
        var limit = clock.instant().minus(IDLE);
        sessions.entrySet().removeIf(entry -> {
            if (entry.getValue().touched.isAfter(limit)) return false;
            if (entry.getValue().screen.isPresent()) old.add(entry.getKey());
            return true;
        });
        return old;
    }

    /**
     * How long until the next one is too old.
     */
    synchronized Optional<Duration> untilNext() {
        return sessions.values().stream().map(Session::touched).min(Instant::compareTo)
            .map(oldest -> Duration.between(clock.instant(), oldest.plus(IDLE)));
    }
}
