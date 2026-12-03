package kr.hirest.plugman.core.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Remembers what it was told, without colours.
 */
public final class TestActor implements Actor {
    private final boolean console;
    private final Set<String> permissions;
    private final List<String> lines = new CopyOnWriteArrayList<>();
    private volatile boolean gone;
    private volatile int refused;

    private TestActor(boolean console, Set<String> permissions) {
        this.console = console;
        this.permissions = permissions;
    }

    public static TestActor console() {
        return new TestActor(true, Set.of());
    }

    public static TestActor admin() {
        return with("plugman.admin");
    }

    public static TestActor with(String... permissions) {
        return new TestActor(false, Set.of(permissions));
    }

    public List<String> lines() {
        return List.copyOf(lines);
    }

    public String text() {
        return String.join("\n", lines);
    }

    public void clear() {
        lines.clear();
    }

    /**
     * From now on send throws.
     */
    public void leave() {
        gone = true;
    }

    public int refused() {
        return refused;
    }

    @Override
    public void send(Component line) {
        if (gone) {
            refused++;
            throw new IllegalStateException("left");
        }
        lines.add(PlainTextComponentSerializer.plainText().serialize(line));
    }

    @Override
    public boolean has(String permission) {
        if (gone) throw new IllegalStateException("left");
        return permissions.contains(permission);
    }

    @Override
    public boolean isConsole() {
        return console;
    }

    @Override
    public Optional<UUID> player() {
        return console ? Optional.empty() : Optional.of(new UUID(1, 2));
    }

    @Override
    public String name() {
        return console ? "CONSOLE" : "Tester";
    }
}
