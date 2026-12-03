package kr.hirest.plugman.paper.leak;

/**
 * One kind of place the cheap probe looks at. {@code name} is what a "not checked" line calls it.
 */
record Group(HolderText name, Check check) {
    @FunctionalInterface
    interface Check {
        void run(ServerView view, LoaderSet owned, Scan scan);
    }
}
