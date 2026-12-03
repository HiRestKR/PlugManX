package kr.hirest.plugman.paper.ui;

import io.papermc.paper.connection.PlayerCommonConnection;
import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.event.player.PaperPlayerCustomClickEvent;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.ui.NoticeScreen;
import kr.hirest.plugman.core.ui.Screen;
import kr.hirest.plugman.core.ui.UiAction;
import kr.hirest.plugman.core.ui.UiButton;
import kr.hirest.plugman.core.ui.UiInputs;
import net.kyori.adventure.dialog.DialogLike;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Clicks in, dialogs out: keys, inputs, threads, the end. */
class ScreenPlumbingTest {
    private static final UUID ID = new UUID(3, 4);
    private static final Screen SCREEN = new NoticeScreen(7, Component.text("t"), List.of(Component.text("b")),
        new UiButton(Component.text("ok"), Optional.empty(), new UiAction.Close()));

    private final List<String> log = new ArrayList<>();
    private final ScreenListener listener = new ScreenListener((player, serial, index, inputs) -> log.add(player + " " + serial + " " + index + " " + inputs),
        player -> log.add("quit " + player));

    private static Player player(List<String> log) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> ID;
            case "showDialog" -> log.add("show");
            case "closeDialog" -> log.add("close");
            default -> throw new AssertionError(method.getName());
        });
    }

    private void click(String key, Tag payload, boolean game) {
        var type = game ? PlayerGameConnection.class : PlayerCommonConnection.class;
        var connection = (PlayerCommonConnection) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> player(log));
        listener.onClick(new PaperPlayerCustomClickEvent(Key.key(key), connection, payload));
    }

    @Test
    void aClickIsForwardedWithItsInputs() {
        var tag = new CompoundTag();
        tag.putString("q", "abc");
        tag.putBoolean("data", true);
        tag.putBoolean("force", false);
        click("plugmanx:ui/12345/7", tag, true);
        assertEquals(List.of(ID + " 12345 7 " + new UiInputs("abc", true, false)), log);
    }

    @Test
    void missingAndWrongInputsCountAsEmpty() {
        var wrong = new CompoundTag();
        wrong.putInt("q", 3);
        wrong.putString("data", "true");
        wrong.put("force", new CompoundTag());
        for (var payload : new Tag[]{null, StringTag.valueOf("x"), new CompoundTag(), wrong}) click("plugmanx:ui/1/0", payload, true);
        assertEquals(List.of(ID + " 1 0 " + UiInputs.NONE), log.stream().distinct().toList());
        assertEquals(4, log.size());
    }

    @Test
    void whatIsNoButtonIsIgnored() {
        for (var key : List.of("other:ui/1/0", "plugmanx:ui/1", "plugmanx:ui/a/0", "plugmanx:ui/-1/0", "plugmanx:ui/1/0/2", "plugmanx:ui/9999999999999999999/0",
            "plugmanx:ui/1/9999", "plugmanx:x/1/0", "plugmanx:ui//")) click(key, null, true);
        click("plugmanx:ui/1/0", null, false);
        assertEquals(List.of(), log);
        assertEquals(new ClickKey(1L << 53, 21), ClickKey.parse(ClickKey.of(1L << 53, 21)).orElseThrow());
    }

    /** Main tasks by hand. */
    private static final class Hand implements Tasks {
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        boolean main;
        boolean gone;

        @Override
        public void main(Runnable r) {
            if (gone) throw new IllegalStateException("the plugin is disabled");
            queue.add(r);
        }

        @Override
        public void async(Runnable r) {
            throw new AssertionError();
        }

        @Override
        public void asyncLater(Duration d, Runnable r) {
            throw new AssertionError();
        }

        @Override
        public boolean onMain() {
            return main;
        }

        void run() {
            main = true;
            for (Runnable r; (r = queue.poll()) != null; ) r.run();
            main = false;
        }
    }

    private static final DialogLike DIALOG = new DialogLike() {
    };

    @Test
    void offTheMainThreadItWaitsForATask() {
        var tasks = new Hand();
        var screens = new DialogScreens(tasks, id -> {
            if (!tasks.main) throw new AssertionError("off main");
            return Optional.of(player(log));
        }, screen -> DIALOG);
        screens.show(ID, SCREEN);
        screens.close(ID);
        assertEquals(List.of(), log);
        tasks.run();
        assertEquals(List.of("show", "close"), log, "in order");
        tasks.main = true;
        screens.show(ID, SCREEN);
        assertEquals(List.of("show", "close", "show"), log, "at once in a main task");
    }

    @Test
    void atTheEndItClosesAtOnce() {
        var tasks = new Hand();
        tasks.gone = true;
        var screens = new DialogScreens(tasks, id -> Optional.of(player(log)), screen -> DIALOG);
        screens.close(ID);
        assertEquals(List.of("close"), log);
    }

    @Test
    void nobodyOnlineIsNothing_andABrokenDialogIsTheCallersInAMainTask() {
        var tasks = new Hand();
        tasks.main = true;
        new DialogScreens(tasks, id -> Optional.empty(), screen -> {
            throw new AssertionError("not made for nobody");
        }).show(ID, SCREEN);
        var broken = new DialogScreens(tasks, id -> Optional.of(player(log)), screen -> {
            throw new IllegalStateException("bad dialog");
        });
        assertThrows(IllegalStateException.class, () -> broken.show(ID, SCREEN));
        tasks.main = false;
        broken.show(ID, SCREEN);
        tasks.run();
        assertEquals(List.of(), log);
    }
}
