package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.platform.UnloadTicket;

/**
 * Takes the tickets of unloaded plugins to watch their class loaders. Called off the main thread, in TRACK.
 */
public interface LeakSink {
    void track(UnloadTicket ticket);
}
