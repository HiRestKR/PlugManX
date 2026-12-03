package kr.hirest.plugman.core.config;

/**
 * Keys that have another name on every platform.
 */
public enum ConfigFlavor {
    SERVER("showPaperWarning", "paperReloadDebug"),
    VELOCITY("showVelocityWarning", "velocityReloadDebug");

    private final String warningKey;
    private final String debugKey;

    ConfigFlavor(String warningKey, String debugKey) {
        this.warningKey = warningKey;
        this.debugKey = debugKey;
    }

    String warningKey() {
        return warningKey;
    }

    String debugKey() {
        return debugKey;
    }
}
