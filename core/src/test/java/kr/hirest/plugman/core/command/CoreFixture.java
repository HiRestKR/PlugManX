package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.config.ConfigFlavor;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import kr.hirest.plugman.core.testkit.FakeTasks;
import kr.hirest.plugman.core.update.HttpSettings;
import kr.hirest.plugman.core.wire.CoreEnv;
import kr.hirest.plugman.core.wire.CoreServices;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A fake server with the whole of core on it.
 */
public final class CoreFixture {
    public final Path root;
    public final FakePlatform platform;
    public final FakeTasks tasks;
    public final ServerView view;
    /**
     * Gets every console line before it is kept.
     */
    public volatile java.util.function.Consumer<String> onConsole = line -> {
    };
    public final List<String> console = new CopyOnWriteArrayList<>();
    public final List<String> results = new CopyOnWriteArrayList<>();
    public final List<UUID> opened = new CopyOnWriteArrayList<>();
    public volatile boolean guiWorks = true;
    private final boolean velocity;
    public CoreServices core;

    private static final java.util.Queue<CoreServices> OPEN = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * For the end of every test: no store may keep its folder.
     */
    public static void closeAll() {
        for (CoreServices next; (next = OPEN.poll()) != null; ) next.close();
    }

    private CoreFixture(Path root, FakePlatform platform, boolean velocity) {
        this.root = root;
        this.platform = platform;
        this.velocity = velocity;
        tasks = platform.tasks();
        view = new ServerView(platform);
    }

    public static CoreFixture server(Path root, FakePlugin... running) {
        return new CoreFixture(root, FakePlatform.server(root).running(running), false);
    }

    public static CoreFixture velocity(Path root, FakePlugin... running) {
        return new CoreFixture(root, FakePlatform.velocity(root).running(running), true);
    }

    /**
     * Starts core and runs its start tasks.
     */
    public CoreFixture start() {
        startOnly();
        tasks.runUntilIdle();
        return this;
    }

    public CoreFixture startOnly() {
        startOn(view.platform);
        return this;
    }

    /**
     * Starts core on another view of the fake server.
     */
    public CoreServices startOn(kr.hirest.plugman.core.platform.Platform view) {
        Optional<GuiOpener> gui = velocity ? Optional.empty() : Optional.of(player -> {
            if (!tasks.onMain()) throw new AssertionError("gui off main");
            opened.add(player);
            return guiWorks;
        });
        var profile = new CommandProfile(velocity ? "plugmanvelocity" : "plugman", gui, !velocity);
        core = CoreServices.start(view, new CoreEnv(template(velocity), velocity ? ConfigFlavor.VELOCITY : ConfigFlavor.SERVER,
            Optional.empty(), root, profile, line -> {
                var text = PlainTextComponentSerializer.plainText().serialize(line);
                onConsole.accept(text);
                console.add(text);
            },
            results::add, platform.clock(), platform.clock()::nanos, ZoneOffset.UTC,
            // nobody listens there
            new HttpSettings(URI.create("http://127.0.0.1:1"), URI.create("http://127.0.0.1:1"), Duration.ofSeconds(2), "test")));
        OPEN.add(core);
        return core;
    }

    private static String template(boolean velocity) {
        try {
            return Files.readString(Path.of("..", velocity ? "velocity" : "leaf", "src", "main", "resources", "config.yml"));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    public void run(Actor actor, String command) {
        core.router().execute(actor, "plugman", command.isEmpty() ? new String[0] : command.split(" "));
    }

    /**
     * Runs a command to its end and gives what was answered.
     */
    public String ask(TestActor actor, String command) {
        actor.clear();
        run(actor, command);
        tasks.runUntilIdle();
        return actor.text();
    }

    public String ask(String command) {
        return ask(TestActor.admin(), command);
    }

    /**
     * Completions, with a fresh snapshot.
     */
    public List<String> suggest(Actor actor, String... args) {
        platform.clock().advance(Duration.ofSeconds(2));
        core.router().suggest(actor, args);
        tasks.runUntilIdle();
        return core.router().suggest(actor, args);
    }
}
