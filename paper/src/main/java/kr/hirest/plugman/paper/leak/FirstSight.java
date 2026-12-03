package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.UnloadTicket;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;

/**
 * When the probe first saw each ticket. A ticket carries no time of its own, and the tracker's first probe comes some
 * seconds after the unload, so the age counted here is a little shorter than the real one. Tickets are held weakly and
 * compared by identity; entries of collected tickets go away on the next call. Any thread.
 */
final class FirstSight {
    private record Sight(WeakReference<UnloadTicket> ticket, Instant at) {
    }

    private final InstantSource clock;
    private final List<Sight> sights = new ArrayList<>();

    FirstSight(InstantSource clock) {
        this.clock = clock;
    }

    /** Time since the probe first saw the ticket; zero when this is the first sight. */
    synchronized Duration age(UnloadTicket ticket) {
        var now = clock.instant();
        sights.removeIf(sight -> sight.ticket().refersTo(null));
        for (var sight : sights) {
            if (sight.ticket().refersTo(ticket)) return Duration.between(sight.at(), now);
        }
        sights.add(new Sight(new WeakReference<>(ticket), now));
        return Duration.ZERO;
    }
}
