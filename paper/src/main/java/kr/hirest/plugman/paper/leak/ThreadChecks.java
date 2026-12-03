package kr.hirest.plugman.paper.leak;

/**
 * Code of the old plugin that still executes: threads, Bukkit workers and async scheduler tasks. A thread's Runnable
 * cannot be read, so a pool thread that runs old code is seen only through its context class loader.
 */
final class ThreadChecks {
    private ThreadChecks() {
    }

    static void threads(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var thread : view.threads()) {
            if (scan.over(round++)) return;
            if (thread == null || !thread.isAlive()) continue;
            if (owned.ownsObject(thread)) scan.add(HolderText.THREAD_CLASS, Masking.safe(thread.getName()), thread.getClass().getName());
            else if (Trust.server(thread.getClass()) && owned.owns(thread.getContextClassLoader())) scan.add(HolderText.THREAD_CONTEXT, Masking.safe(thread.getName()));
        }
    }

    static void workers(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var worker : view.workers()) {
            if (scan.over(round++)) return;
            if (!owned.ownsObject(worker.getOwner())) continue;
            var thread = worker.getThread();
            if (thread == null) scan.add(HolderText.WORKER_NO_THREAD, worker.getTaskId());
            else scan.add(HolderText.WORKER, worker.getTaskId(), Masking.safe(thread.getName()));
        }
    }

    static void asyncTasks(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var task : view.asyncTasks()) {
            if (scan.over(round++)) return;
            if (owned.ownsObject(task.getOwningPlugin())) scan.add(HolderText.ASYNC_TASK, task.getExecutionState().name());
        }
    }
}
