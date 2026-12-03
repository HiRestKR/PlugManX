package kr.hirest.plugman.paper.leak;

/**
 * Netty handlers of players' connections whose class the old plugin defined. Only names are read; no handler is removed.
 */
final class ConnectionChecks {
    private ConnectionChecks() {
    }

    static void handlers(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var player : view.pipelines().entrySet()) {
            if (scan.over(round++)) return;
            for (var handler : player.getValue().toMap().entrySet()) {
                if (owned.ownsObject(handler.getValue())) scan.add(HolderText.NETTY, player.getKey(), Masking.safe(handler.getKey()), Names.of(handler.getValue()));
            }
        }
    }
}
