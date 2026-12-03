package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.PlayerHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Gives players and the console the proxy's own permission function back when the one they have was made by the target.
 * A player's function is written only on that player's event loop, as one field write; this thread waits for those writes
 * with a bound and never runs on a netty thread. The console gets {@code ALWAYS_TRUE}, the proxy's own default. A player in
 * the middle of a login is not in the player list yet; the delayed pass catches it. Engine thread; idempotent; an error on
 * one player is recorded and the next one runs. Does nothing when the proxy lacks the permission field.
 */
public final class PermissionCleaner {
    private static final String FIELD = "com.velocitypowered.proxy.connection.client.ConnectedPlayer#permissionFunction";
    private static final long WAIT_MILLIS = 1500;

    private final PlayerHandles players;
    private final ProxyServer server;
    private final boolean off;

    public PermissionCleaner(VelocityInternals internals, ProxyServer server) {
        players = internals.players();
        this.server = Objects.requireNonNull(server, "server");
        off = internals.absentOptional().contains(FIELD);
    }

    public int clean(CleanTarget target, CleanLog log) {
        return clean(target.loader(), log);
    }

    /** @return how many functions were replaced */
    public int clean(ClassLoader loader, CleanLog log) {
        if (off) return 0;
        var changed = new AtomicInteger();
        var everyone = new ArrayList<>(server.getAllPlayers());
        var pending = new CountDownLatch(everyone.size());
        for (var player : everyone) {
            var finished = new AtomicBoolean();
            Runnable finish = () -> {
                if (finished.compareAndSet(false, true)) pending.countDown();
            };
            try {
                var connection = players.connection(player);
                if (!CleanTarget.ownedBy(loader, players.permissionFunction(player)) || players.isClosed(connection)) {
                    finish.run();
                    continue;
                }
                players.eventLoop(connection).execute(() -> {
                    try {
                        if (CleanTarget.ownedBy(loader, players.permissionFunction(player))) {
                            players.setPermissionFunction(player, players.defaultPermissions().createFunction(player));
                            changed.incrementAndGet();
                        }
                    } catch (Throwable thrown) {
                        log.failure(MessageKey.CLEAN_PERMISSION_FUNCTIONS, thrown);
                    } finally {
                        finish.run();
                    }
                });
            } catch (Throwable thrown) {
                log.failure(MessageKey.CLEAN_PERMISSION_FUNCTIONS, thrown);
                finish.run();
            }
        }
        log.guard(MessageKey.CLEAN_PERMISSION_FUNCTIONS, () -> {
            if (!pending.await(WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                log.residue(MessageKey.RESIDUE_REMAINING, MessageKey.CLEAN_PERMISSION_FUNCTIONS, pending.getCount(), "event loop");
            }
        });
        log.guard(MessageKey.CLEAN_PERMISSION_FUNCTIONS, () -> {
            var console = server.getConsoleCommandSource();
            if (!CleanTarget.ownedBy(loader, players.consolePermissionFunction(console))) return;
            players.setConsolePermissionFunction(console, PermissionFunction.ALWAYS_TRUE);
            changed.incrementAndGet();
        });
        log.count(MessageKey.CLEAN_PERMISSION_FUNCTIONS, changed.get());
        return changed.get();
    }

    /** How many functions of players and the console still belong to the loader. */
    public int remaining(ClassLoader loader) {
        if (off) return 0;
        var count = 0;
        for (var player : new ArrayList<>(server.getAllPlayers())) {
            if (CleanTarget.ownedBy(loader, players.permissionFunction(player))) count++;
        }
        if (CleanTarget.ownedBy(loader, players.consolePermissionFunction(server.getConsoleCommandSource()))) count++;
        return count;
    }
}
