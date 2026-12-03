package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.util.Copies;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An engine call failed. Says at which step, and what is left of the plugin.
 */
public final class EngineException extends Exception {
    private final transient Step step;
    private final transient PluginId id;
    private final transient Left left;
    private final transient Optional<UnloadTicket> ticket;
    private final transient List<String> residues;

    /**
     * @param cause may be null
     */
    public EngineException(Step step, PluginId id, Left left, Optional<UnloadTicket> ticket, List<String> residues,
                           String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.step = Objects.requireNonNull(step, "step");
        this.id = Objects.requireNonNull(id, "id");
        this.left = Objects.requireNonNull(left, "left");
        this.ticket = Objects.requireNonNull(ticket, "ticket");
        this.residues = Copies.list(residues, "residues");
    }

    public Step step() {
        return step;
    }

    public PluginId id() {
        return id;
    }

    public Left left() {
        return left;
    }

    /**
     * Present when class loaders were let go before the failure, so that they can be tracked.
     */
    public Optional<UnloadTicket> ticket() {
        return ticket;
    }

    public List<String> residues() {
        return residues;
    }
}
