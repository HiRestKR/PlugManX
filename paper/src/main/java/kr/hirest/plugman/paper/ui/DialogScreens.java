package kr.hirest.plugman.paper.ui;

import kr.hirest.plugman.core.platform.ScreenSink;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.ui.Screen;
import net.kyori.adventure.dialog.DialogLike;
import org.bukkit.entity.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Shows screens as dialogs. Showing and closing only send a packet and touch no world or entity, so the global tick is as
 * good as the player's own scheduler, also while worlds tick in parallel; and it keeps the order: core decides in a main
 * task and the packet leaves in that task, where the entity scheduler would add a tick and drop everything once PlugManX
 * is disabled. A call from elsewhere waits for a main task. When none is taken any more (the end of PlugManX, on the main
 * thread) the packet is sent at once. Any thread; a player is looked up when needed and not kept.
 */
public final class DialogScreens implements ScreenSink {
    private static final Logger LOG = LoggerFactory.getLogger(DialogScreens.class);

    private final Tasks tasks;
    private final Function<UUID, Optional<? extends Player>> players;
    private final Function<Screen, ? extends DialogLike> renderer;

    public DialogScreens(Tasks tasks, Function<UUID, Optional<? extends Player>> players, Function<Screen, ? extends DialogLike> renderer) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.players = Objects.requireNonNull(players, "players");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
    }

    /** Throws when the dialog cannot be made and this is a main task; otherwise that is logged. */
    @Override
    public void show(UUID player, Screen s) {
        Objects.requireNonNull(s, "s");
        onMain(player, online -> online.showDialog(renderer.apply(s)));
    }

    @Override
    public void close(UUID player) {
        onMain(player, Player::closeDialog);
    }

    private void onMain(UUID player, Consumer<Player> job) {
        Objects.requireNonNull(player, "player");
        if (!tasks.onMain() && queued(() -> {
            try {
                now(player, job);
            } catch (RuntimeException | LinkageError e) {
                LOG.error("Cannot show or close a screen", e);
            }
        })) return;
        now(player, job);
    }

    private void now(UUID player, Consumer<Player> job) {
        players.apply(player).ifPresent(job);
    }

    private boolean queued(Runnable job) {
        try {
            tasks.main(job);
            return true;
        } catch (RuntimeException e) {
            LOG.debug("The server takes no task any more", e);
            return false;
        }
    }
}
