package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;

import java.util.Objects;
import java.util.Optional;

/**
 * What the update check found for one plugin. {@code reason} is the line to show, one of the {@code check.*} messages
 * that belongs to the state.
 *
 * @param installed the version on this server
 * @param latest    the newest release, for OUTDATED
 * @param source    {@code Modrinth} or {@code Hangar}, when one gave the answer
 */
public record UpdateResult(PluginId id, String installed, State state, Optional<String> latest, Optional<String> source,
                           Reason reason) {
    public enum State {
        UP_TO_DATE(MessageKey.CHECK_UP_TO_DATE),
        OUTDATED(MessageKey.CHECK_OUT_OF_DATE),
        /**
         * The project has no release for this game version.
         */
        NO_GAME_VERSION(MessageKey.CHECK_NO_GAME_VERSION),
        /**
         * No registered project has this file, and no Hangar project is configured for the plugin.
         */
        UNKNOWN(MessageKey.CHECK_UNKNOWN),
        EXCLUDED(MessageKey.CHECK_EXCLUDED),
        ERROR(MessageKey.CHECK_ERROR);

        private final MessageKey key;

        State(MessageKey key) {
            this.key = key;
        }

        public MessageKey key() {
            return key;
        }
    }

    public UpdateResult {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(installed, "installed");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(latest, "latest");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(reason, "reason");
        if (reason.key() != state.key()) throw new IllegalArgumentException(state + " is shown with " + state.key().path());
    }

    static UpdateResult upToDate(PluginId id, String installed, String source) {
        return new UpdateResult(id, installed, State.UP_TO_DATE, Optional.empty(), Optional.of(source),
            Reason.of(MessageKey.CHECK_UP_TO_DATE, id.name(), installed));
    }

    static UpdateResult outdated(PluginId id, String installed, String latest, String source) {
        return new UpdateResult(id, installed, State.OUTDATED, Optional.of(latest), Optional.of(source),
            Reason.of(MessageKey.CHECK_OUT_OF_DATE, id.name(), installed, latest, source));
    }

    static UpdateResult noGameVersion(PluginId id, String installed, String source) {
        return new UpdateResult(id, installed, State.NO_GAME_VERSION, Optional.empty(), Optional.of(source),
            Reason.of(MessageKey.CHECK_NO_GAME_VERSION, id.name()));
    }

    static UpdateResult unknown(PluginId id, String installed) {
        return new UpdateResult(id, installed, State.UNKNOWN, Optional.empty(), Optional.empty(),
            Reason.of(MessageKey.CHECK_UNKNOWN, id.name()));
    }

    static UpdateResult excluded(PluginId id, String installed) {
        return new UpdateResult(id, installed, State.EXCLUDED, Optional.empty(), Optional.empty(),
            Reason.of(MessageKey.CHECK_EXCLUDED, id.name()));
    }

    /**
     * @param cause a String or a Reason
     */
    static UpdateResult error(PluginId id, String installed, Object cause) {
        return new UpdateResult(id, installed, State.ERROR, Optional.empty(), Optional.empty(),
            Reason.of(MessageKey.CHECK_ERROR, id.name(), cause));
    }
}
