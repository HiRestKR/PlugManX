package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.command.CommandProfile;
import kr.hirest.plugman.core.config.ConfigFlavor;
import kr.hirest.plugman.core.update.HttpSettings;
import net.kyori.adventure.text.Component;

import java.nio.file.Path;
import java.time.InstantSource;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * What a platform brings along besides {@link kr.hirest.plugman.core.platform.Platform}.
 *
 * @param configTemplate text of the bundled config.yml
 * @param importConfig   config.yml of an older data folder
 * @param serverFolder   paths are shown relative to it
 * @param console        prints a line to the console; called on any thread
 * @param resultLine     prints the {@code PLUGMAN-RESULT} line; called on any thread
 * @param clock          wall clock
 * @param nanos          the clock that times steps; {@code System::nanoTime}
 */
public record CoreEnv(String configTemplate, ConfigFlavor flavor, Optional<Path> importConfig, Path serverFolder,
                      CommandProfile profile, Consumer<Component> console, Consumer<String> resultLine,
                      InstantSource clock, LongSupplier nanos, ZoneId zone, HttpSettings http) {
    public CoreEnv {
        Objects.requireNonNull(configTemplate, "configTemplate");
        Objects.requireNonNull(flavor, "flavor");
        Objects.requireNonNull(importConfig, "importConfig");
        Objects.requireNonNull(serverFolder, "serverFolder");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(console, "console");
        Objects.requireNonNull(resultLine, "resultLine");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(nanos, "nanos");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(http, "http");
    }
}
