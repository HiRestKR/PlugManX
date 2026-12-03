package kr.hirest.plugman.paper.testkit;

import java.util.function.Supplier;

/** A class of a plugin whose frame is on the stack while it calls back. */
public class StackProbe {
    public Object call(Supplier<Object> action) {
        return action.get();
    }
}
