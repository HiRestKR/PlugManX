package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.SelfCheck;

import java.util.List;

/**
 * What PlugManX adds to the start lines of core (which says whether it is ready): {@code start.unverified} when
 * {@code showPaperWarning} is on and the server build is not a verified one. Pure.
 */
final class StartupLines {
    private StartupLines() {
    }

    static List<Reason> of(SelfCheck check, ServerBuild build, boolean showWarning) {
        if (!check.ok() || !showWarning || build.verified()) return List.of();
        return List.of(Reason.of(MessageKey.START_UNVERIFIED, build.text(), ServerBuild.verifiedText()));
    }
}
