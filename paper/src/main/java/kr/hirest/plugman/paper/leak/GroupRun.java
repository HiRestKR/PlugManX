package kr.hirest.plugman.paper.leak;

import java.util.ArrayList;
import java.util.List;

/**
 * Runs the groups of a probe one after the other until the budget of the scan is used up. A group that throws becomes a
 * "not checked" holder of its own; the groups that were not reached are named in one more.
 */
final class GroupRun {
    private GroupRun() {
    }

    static void run(List<Group> groups, ServerView view, LoaderSet owned, Scan scan) {
        var skipped = new ArrayList<HolderText>();
        for (var i = 0; i < groups.size(); i++) {
            if (scan.expired()) {
                for (var rest = i; rest < groups.size(); rest++) skipped.add(groups.get(rest).name());
                break;
            }
            var group = groups.get(i);
            scan.enter(group.name());
            try {
                group.check().run(view, owned, scan);
            } catch (RuntimeException | LinkageError failed) {
                scan.notChecked(group.name(), Trust.server(failed.getClass()) ? failed.getClass().getSimpleName() : failed.getClass().getName());
            }
        }
        scan.notChecked(skipped);
    }
}
