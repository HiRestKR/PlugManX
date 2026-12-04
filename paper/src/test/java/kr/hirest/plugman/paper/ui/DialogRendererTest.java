package kr.hirest.plugman.paper.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import io.papermc.paper.dialog.PaperDialog;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.data.util.Conversions;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.ui.ConfirmScreen;
import kr.hirest.plugman.core.ui.DetailScreen;
import kr.hirest.plugman.core.ui.ListScreen;
import kr.hirest.plugman.core.ui.NoticeScreen;
import kr.hirest.plugman.core.ui.ResultScreen;
import kr.hirest.plugman.core.ui.Screen;
import kr.hirest.plugman.core.ui.UiAction;
import kr.hirest.plugman.core.ui.UiButton;
import kr.hirest.plugman.core.ui.UiSearch;
import kr.hirest.plugman.core.ui.UiToggle;
import kr.hirest.plugman.paper.registry.VanillaServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.dialog.ConfirmationDialog;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.NoticeDialog;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real dialogs of the server, through its codec both ways, so its limits are the ones that count. */
class DialogRendererTest {
    private static final long SERIAL = 1_800_000_000_000L << 10;
    private static final UiAction ACTION = new UiAction.ToList();

    private static UiButton button(String label) {
        return new UiButton(Component.text(label, NamedTextColor.GREEN), Optional.of(Component.text("tip")), ACTION);
    }

    private static List<UiButton> buttons(int count) {
        return IntStream.range(0, count).mapToObj(i -> button("b" + i)).toList();
    }

    private static List<Component> lines(int count) {
        return IntStream.range(0, count).mapToObj(i -> (Component) Component.text("line " + i)).toList();
    }

    private static ListScreen list(String query, int grid) {
        return new ListScreen(SERIAL, Component.text("title"), lines(2), new UiSearch(UiSearch.QUERY, Component.text("검색"), query, 32), buttons(grid), button("exit"));
    }

    private static Dialog dialog(Screen screen) {
        var conversions = new Conversions(new RegistryOps.HolderLookupAdapter(VanillaServer.get().access()));
        io.papermc.paper.dialog.Dialog api = conversions.createApiInstanceFromBuilder(RegistryKey.DIALOG, DialogRenderer.builder(screen));
        return PaperDialog.bukkitToMinecraftHolder(api).value();
    }

    /** What the client is sent; the server reads it back, so every rule of the codec holds. */
    private static JsonObject sent(Screen screen) {
        var ops = VanillaServer.get().access().createSerializationContext(JsonOps.INSTANCE);
        var json = Dialog.DIRECT_CODEC.encodeStart(ops, dialog(screen)).getOrThrow();
        Dialog.DIRECT_CODEC.parse(ops, json).getOrThrow();
        return json.getAsJsonObject();
    }

    private static List<String> ids(JsonArray actions) {
        var ids = new ArrayList<String>();
        actions.forEach(one -> ids.add(one.getAsJsonObject().getAsJsonObject("action").get("id").getAsString()));
        return ids;
    }

    private static void common(JsonObject json) {
        assertFalse(json.get("pause").getAsBoolean());
        assertEquals("none", json.get("after_action").getAsString());
        assertTrue(!json.has("can_close_with_escape") || json.get("can_close_with_escape").getAsBoolean());
        widths(json);
    }

    /** Every width anywhere is in the range of the codec and one of ours. */
    private static void widths(JsonObject json) {
        for (var entry : json.entrySet()) {
            if (entry.getKey().equals("width")) assertTrue(List.of(302, 150, 400).contains(entry.getValue().getAsInt()), json.toString());
            if (entry.getValue().isJsonObject()) widths(entry.getValue().getAsJsonObject());
            if (entry.getValue().isJsonArray()) entry.getValue().getAsJsonArray().forEach(one -> {
                if (one.isJsonObject()) widths(one.getAsJsonObject());
            });
        }
    }

    @Test
    void theListHasSearchButtonsInOrderAndAnExit() {
        for (var grid : List.of(2, 20)) {
            var screen = list("a".repeat(32), grid);
            var made = assertInstanceOf(MultiActionDialog.class, dialog(screen));
            assertEquals(2, made.columns());
            assertEquals(grid, made.actions().size());
            assertTrue(made.exitAction().isPresent());
            assertEquals(made.exitAction().get().action(), made.onCancel(), "the escape key is the exit");
            var json = sent(screen);
            common(json);
            assertEquals(IntStream.range(0, grid).mapToObj(i -> "plugmanx:ui/" + SERIAL + "/" + i).toList(), ids(json.getAsJsonArray("actions")));
            assertEquals("plugmanx:ui/" + SERIAL + "/" + grid, json.getAsJsonObject("exit_action").getAsJsonObject("action").get("id").getAsString());
            var input = json.getAsJsonArray("inputs").get(0).getAsJsonObject();
            assertEquals("q", input.get("key").getAsString());
            assertEquals(32, input.get("initial").getAsString().length());
            assertEquals(302, input.get("width").getAsInt());
        }
    }

    @Test
    void theServerRefusesWhatTheSpecForbids() {
        assertThrows(RuntimeException.class, () -> sent(list("a".repeat(33), 2)), "initial longer than its limit");
        assertThrows(RuntimeException.class, () -> sent(list("", 0)), "no action");
    }

    @Test
    void theDetailHasCheckBoxes() {
        var screen = new DetailScreen(SERIAL, Component.text("A"), lines(9), List.of(new UiToggle(UiToggle.DATA, Component.text("d")),
            new UiToggle(UiToggle.FORCE, Component.text("f"))), buttons(4), button("back"));
        assertInstanceOf(MultiActionDialog.class, dialog(screen));
        var json = sent(screen);
        common(json);
        assertEquals(2, json.getAsJsonArray("inputs").size());
        assertTrue(json.toString().contains("line 0") && json.toString().contains("line 8"));
        var none = sent(new DetailScreen(SERIAL, Component.text("A"), lines(1), List.of(), buttons(1), button("back")));
        assertTrue(!none.has("inputs") || none.getAsJsonArray("inputs").isEmpty());
    }

    @Test
    void confirmationAndNoticeAnswerTheEscapeKey() {
        var confirm = new ConfirmScreen(SERIAL, Component.text("확인"), lines(40), button("yes"), button("no"));
        var made = assertInstanceOf(ConfirmationDialog.class, dialog(confirm));
        assertEquals(made.noButton().action(), made.onCancel());
        var json = sent(confirm);
        common(json);
        assertEquals("plugmanx:ui/" + SERIAL + "/0", json.getAsJsonObject("yes").getAsJsonObject("action").get("id").getAsString());
        assertEquals("plugmanx:ui/" + SERIAL + "/1", json.getAsJsonObject("no").getAsJsonObject("action").get("id").getAsString());
        var notice = new NoticeScreen(SERIAL, Component.text("작업 중"), lines(1), button("ok"));
        var shown = assertInstanceOf(NoticeDialog.class, dialog(notice));
        assertEquals(shown.action().action(), shown.onCancel());
        common(sent(notice));
    }

    @Test
    void theResultIsAGrid_andAnEmptyBodyIsLeftOut() {
        var screen = new ResultScreen(SERIAL, Component.text("작업 결과"), lines(60), buttons(2), button("close"));
        assertInstanceOf(MultiActionDialog.class, dialog(screen));
        common(sent(screen));
        sent(new ResultScreen(SERIAL, Component.text("작업 결과"), List.of(), buttons(2), button("close")));
    }

    /** The path of a report does not wrap at a space, so the result is wider than the other screens. */
    @Test
    void onlyTheResultBodyIsWide() {
        assertEquals(400, bodyWidth(sent(new ResultScreen(SERIAL, Component.text("작업 결과"), lines(3), buttons(2), button("close")))));
        assertEquals(302, bodyWidth(sent(list("", 2))));
        assertEquals(302, bodyWidth(sent(new DetailScreen(SERIAL, Component.text("A"), lines(3), List.of(), buttons(1), button("back")))));
        assertEquals(302, bodyWidth(sent(new ConfirmScreen(SERIAL, Component.text("A"), lines(3), button("yes"), button("no")))));
        assertEquals(302, bodyWidth(sent(new NoticeScreen(SERIAL, Component.text("A"), lines(3), button("ok")))));
    }

    private static int bodyWidth(JsonObject json) {
        var body = json.get("body");
        var message = body.isJsonArray() ? body.getAsJsonArray().get(0).getAsJsonObject() : body.getAsJsonObject();
        return message.get("width").getAsInt();
    }

    @Test
    void longTextsAndColoursPass() {
        var text = Component.text("x".repeat(200) + " <red>&c").color(NamedTextColor.YELLOW);
        var screen = new DetailScreen(SERIAL, text, List.of(text, text), List.of(), List.of(new UiButton(text, Optional.of(text),
            new UiAction.Preview(Op.RELOAD, "A"))), button("back"));
        assertTrue(sent(screen).toString().contains("<red>&c"), "as it is written");
    }
}
