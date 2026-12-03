package kr.hirest.plugman.paper.leak;

/**
 * Event handler entries that still point at old code. The entry's own plugin may be another one: a plugin can register
 * a listener class that was defined by the old plugin.
 */
final class ListenerChecks {
    private ListenerChecks() {
    }

    static void listeners(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var list : view.handlerLists()) {
            if (scan.over(round++)) return;
            for (var entry : list.getRegisteredListeners()) {
                var listener = owned.ownsObject(entry.getListener());
                var executor = owned.ownsObject(entry.getExecutor());
                var plugin = owned.ownsObject(entry.getPlugin());
                if (!listener && !executor && !plugin) continue;
                var part = listener ? HolderText.PART_LISTENER.text(Names.of(entry.getListener()))
                    : executor ? HolderText.PART_EXECUTOR.text(Names.of(entry.getExecutor())) : HolderText.PART_ENTRY.text();
                scan.add(HolderText.LISTENER, part, Names.plugin(entry.getPlugin(), owned));
            }
        }
    }
}
