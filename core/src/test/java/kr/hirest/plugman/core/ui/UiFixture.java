package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.Actor;
import kr.hirest.plugman.core.command.CommandProfile;
import kr.hirest.plugman.core.command.CoreFixture;
import kr.hirest.plugman.core.config.ConfigFlavor;
import kr.hirest.plugman.core.testkit.FakePlugin;
import kr.hirest.plugman.core.update.HttpSettings;
import kr.hirest.plugman.core.wire.CoreEnv;
import kr.hirest.plugman.core.wire.CoreServices;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.ref.WeakReference;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * The whole of core on the fake server, with players who see screens.
 */
final class UiFixture {
    static final UUID ONE = new UUID(0, 1);
    static final UUID TWO = new UUID(0, 2);

    final CoreFixture f;
    final UiController ui;
    final Map<UUID, Set<String>> online = new ConcurrentHashMap<>();
    final Map<UUID, List<String>> chat = new ConcurrentHashMap<>();
    final List<WeakReference<Actor>> actors = new CopyOnWriteArrayList<>();
    volatile boolean offMainAllowed;
    volatile RuntimeException broken;

    private UiFixture(CoreFixture f) throws Exception {
        this.f = f;
        var template = Files.readString(Path.of("..", "leaf", "src", "main", "resources", "config.yml"));
        f.core = CoreServices.start(f.view.platform, new CoreEnv(template, ConfigFlavor.SERVER, Optional.empty(), f.root,
            CommandProfile.withScreens("plugman", true, this::find), line -> f.console.add(plain(line)), f.results::add,
            f.platform.clock(), f.platform.clock()::nanos, ZoneOffset.UTC,
            new HttpSettings(URI.create("http://127.0.0.1:1"), URI.create("http://127.0.0.1:1"), Duration.ofSeconds(2), "test")));
        ui = f.core.ui().orElseThrow();
        f.tasks.runUntilIdle();
        f.console.clear();
        join(ONE, "plugman.admin");
    }

    static UiFixture start(Path root, FakePlugin... plugins) throws Exception {
        return new UiFixture(CoreFixture.server(root, plugins));
    }

    static UiFixture start(CoreFixture fixture) throws Exception {
        return new UiFixture(fixture);
    }

    void join(UUID player, String... permissions) {
        online.put(player, Set.of(permissions));
        chat.putIfAbsent(player, new CopyOnWriteArrayList<>());
    }

    private Optional<Actor> find(UUID player) {
        if (!f.tasks.onMain() && !offMainAllowed) throw new AssertionError("players off main");
        if (broken != null) throw broken;
        if (!online.containsKey(player)) return Optional.empty();
        var actor = new Player(this, player);
        actors.add(new WeakReference<>(actor));
        return Optional.of(actor);
    }

    private record Player(UiFixture fixture, UUID id) implements Actor {
        @Override
        public void send(Component line) {
            fixture.chat.get(id).add(plain(line));
        }

        @Override
        public boolean has(String permission) {
            return fixture.online.get(id).contains(permission);
        }

        @Override
        public boolean isConsole() {
            return false;
        }

        @Override
        public Optional<UUID> player() {
            return Optional.of(id);
        }

        @Override
        public String name() {
            return "Player" + id.getLeastSignificantBits();
        }
    }

    static String plain(Component line) {
        return PlainTextComponentSerializer.plainText().serialize(line);
    }

    // ---- what a player does ----

    void open() throws Exception {
        open(ONE);
    }

    void open(UUID player) throws Exception {
        if (!f.tasks.callMain(() -> ui.open(player))) throw new AssertionError("not opened");
        f.tasks.runUntilIdle();
    }

    void press(String label) {
        press(ONE, label, UiInputs.NONE);
    }

    void press(String label, UiInputs inputs) {
        press(ONE, label, inputs);
    }

    void press(UUID player, String label, UiInputs inputs) {
        send(player, label, inputs);
        f.tasks.runUntilIdle();
    }

    /**
     * The click only, before any task runs.
     */
    void send(UUID player, String label, UiInputs inputs) {
        var screen = screen(player);
        ui.click(player, screen.serial(), index(screen, label), inputs);
    }

    static int index(Screen screen, String label) {
        var labels = labels(screen);
        var index = labels.indexOf(label);
        if (index < 0) throw new AssertionError(label + " is not in " + labels);
        return index;
    }

    /**
     * From the list to the plan of an operation.
     */
    void preview(String plugin, String label) throws Exception {
        preview(plugin, label, UiInputs.NONE);
    }

    void preview(String plugin, String label, UiInputs inputs) throws Exception {
        open();
        press(plugin);
        press(label, inputs);
    }

    // ---- what a player sees ----

    Screen screen() {
        return screen(ONE);
    }

    Screen screen(UUID player) {
        return f.platform.fakeScreens().open(player).orElseThrow(() -> new AssertionError("no screen, chat " + chat.get(player)));
    }

    boolean closed(UUID player) {
        return f.platform.fakeScreens().open(player).isEmpty();
    }

    <T extends Screen> T screen(Class<T> type) {
        var screen = screen();
        if (!type.isInstance(screen)) throw new AssertionError("expected " + type.getSimpleName() + ", got " + screen);
        return type.cast(screen);
    }

    static List<String> labels(Screen screen) {
        return screen.buttons().stream().map(button -> plain(button.label())).toList();
    }

    static List<String> lines(Screen screen) {
        return screen.body().stream().map(UiFixture::plain).toList();
    }

    String body() {
        return lines(screen()).stream().collect(Collectors.joining("\n"));
    }

    String title() {
        return plain(screen().title());
    }

    String chat() {
        return String.join("\n", chat.get(ONE));
    }

    void finish() {
        f.tasks.runUntilIdle();
        f.tasks.advance(UiRuns.REPORT_WAIT);
        f.tasks.runUntilIdle();
    }

    /**
     * Runs tasks until the plugin is down.
     */
    void untilDown(String plugin) {
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && f.platform.state(plugin) == kr.hirest.plugman.core.model.PluginState.ENABLED; ) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
    }

    static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    static FakePlugin[] many(int count) {
        var list = new ArrayList<FakePlugin>();
        for (var i = 0; i < count; i++) list.add(FakePlugin.of(String.format("P%02d", i)));
        return list.toArray(FakePlugin[]::new);
    }
}
