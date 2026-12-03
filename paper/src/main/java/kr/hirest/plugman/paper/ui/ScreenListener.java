package kr.hirest.plugman.paper.ui;

import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import kr.hirest.plugman.core.ui.UiInputs;
import kr.hirest.plugman.core.ui.UiSearch;
import kr.hirest.plugman.core.ui.UiToggle;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Forwards clicks on screens and departures of players, by UUID. Works on whatever thread the event comes: it only reads
 * the event, and the receiver hops to the main thread before it does anything.
 */
public final class ScreenListener implements Listener {
    /** A click; the numbers and inputs are the client's. Any thread. */
    @FunctionalInterface
    public interface Clicks {
        void click(UUID player, long serial, int index, UiInputs inputs);
    }

    private final Clicks clicks;
    private final Consumer<UUID> quits;

    public ScreenListener(Clicks clicks, Consumer<UUID> quits) {
        this.clicks = Objects.requireNonNull(clicks, "clicks");
        this.quits = Objects.requireNonNull(quits, "quits");
    }

    /** A connection that still configures has no player and no screen of ours. */
    @EventHandler
    public void onClick(PlayerCustomClickEvent event) {
        var key = ClickKey.parse(event.getIdentifier());
        if (key.isEmpty() || !(event.getCommonConnection() instanceof PlayerGameConnection connection)) return;
        clicks.click(connection.getPlayer().getUniqueId(), key.get().serial(), key.get().index(), inputs(event.getDialogResponseView()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        quits.accept(event.getPlayer().getUniqueId());
    }

    /** A field that is missing or of another type counts as empty. */
    private static UiInputs inputs(DialogResponseView view) {
        if (view == null) return UiInputs.NONE;
        return new UiInputs(Objects.requireNonNullElse(view.getText(UiSearch.QUERY), ""), Boolean.TRUE.equals(view.getBoolean(UiToggle.DATA)),
            Boolean.TRUE.equals(view.getBoolean(UiToggle.FORCE)));
    }
}
