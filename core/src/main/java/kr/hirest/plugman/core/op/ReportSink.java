package kr.hirest.plugman.core.op;

/**
 * Writes the report of a finished bundle. Called in TRACK, off the main thread; at shutdown on the thread that stops.
 */
public interface ReportSink {
    void write(kr.hirest.plugman.core.model.Plan plan, kr.hirest.plugman.core.model.Result result);
}
