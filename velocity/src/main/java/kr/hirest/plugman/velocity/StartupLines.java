package kr.hirest.plugman.velocity;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.SelfCheck;

import java.util.ArrayList;
import java.util.List;

/**
 * What PlugManX adds to the start lines of core (which says whether it is ready): {@code start.unverified} when
 * {@code showVelocityWarning} is on and the proxy build is not the verified one, and with {@code velocityReloadDebug} how
 * long the self-check took. Pure.
 */
final class StartupLines {
    private StartupLines() {
    }

    static List<Reason> of(SelfCheck check, String verified, boolean showWarning, boolean debug, long millis) {
        var lines = new ArrayList<Reason>();
        if (check.ok() && showWarning && !check.verifiedAgainst().equals(verified)) {
            lines.add(Reason.of(MessageKey.START_UNVERIFIED, check.verifiedAgainst(), verified));
        }
        if (debug) lines.add(Reason.of(MessageKey.DEBUG_STEP, "SELF_CHECK", PluginId.OPERATION.name(), Long.toString(millis)));
        return List.copyOf(lines);
    }
}
