package kr.hirest.plugman.paper.testkit;

import java.util.logging.Handler;
import java.util.logging.LogRecord;

/** A log handler of a plugin. */
public class OwnedHandler extends Handler {
    @Override
    public void publish(LogRecord record) {
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }
}
