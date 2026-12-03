package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.util.List;

/** What the groups of the cheap and of the deep probe find together, without a time limit and without the walk. */
final class Groups {
    private Groups() {
    }

    static List<Holder> all(ServerView view, UnloadTicket ticket) {
        var owned = LoaderSet.of(ticket);
        var scan = new Scan(System::nanoTime, Long.MAX_VALUE);
        GroupRun.run(CheapGroups.ALL, view, owned, scan);
        GroupRun.run(CheapGroups.ASYNC, view, owned, scan);
        return scan.result();
    }
}
