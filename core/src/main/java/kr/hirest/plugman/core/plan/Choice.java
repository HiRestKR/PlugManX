package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Reason;

import java.util.Objects;

/**
 * Which file {@link PluginFiles} picks for a plugin.
 */
public sealed interface Choice {
    /**
     * This file: a readable plugin of the right name. It may lie in the update folder.
     */
    record Found(JarFileInfo file) implements Choice {
        public Found {
            Objects.requireNonNull(file, "file");
        }
    }

    /**
     * No file, or not a unique one: refused.jar-missing, refused.duplicate-jar, refused.name-mismatch or load.cannot-find.
     */
    record Refused(Reason reason) implements Choice {
        public Refused {
            Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * The only candidate cannot be loaded. The planner puts {@code problem} into refused.jar-invalid.
     */
    record Invalid(JarFileInfo file, Reason problem) implements Choice {
        public Invalid {
            Objects.requireNonNull(file, "file");
            Objects.requireNonNull(problem, "problem");
        }
    }
}
