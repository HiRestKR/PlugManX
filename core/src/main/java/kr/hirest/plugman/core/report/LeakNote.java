package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.util.Copies;

import java.util.List;
import java.util.Objects;

/**
 * What the leak tracking knows about one unloaded plugin. It is written into the report once, when the tracker has
 * a verdict. This is the only type the report package takes from the leak tracking.
 *
 * @param seconds time since the unload
 */
public record LeakNote(PluginId id, String version, Verdict verdict, long seconds, List<Holder> holders) {
    public enum Verdict {
        COLLECTED, WAITING, SUSPECT
    }

    public LeakNote {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(verdict, "verdict");
        holders = Copies.list(holders, "holders");
    }
}
