package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.util.Copies;

import java.util.List;
import java.util.Map;

/**
 * Direct users of a plugin. The planner builds the closure.
 */
public record LinkReport(Map<PluginId, Link> users, List<Reason> risks) {
    public LinkReport {
        users = Copies.map(users, "users");
        risks = Copies.list(risks, "risks");
    }
}
