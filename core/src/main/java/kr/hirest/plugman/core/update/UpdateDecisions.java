package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.model.PluginInfo;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/**
 * Whether a plugin is up to date, from what the two services answered. No I/O.
 */
final class UpdateDecisions {
    static final String MODRINTH = "Modrinth";
    static final String HANGAR = "Hangar";

    private UpdateDecisions() {
    }

    /**
     * Up to date when the newest release holds our file or is our version; also when it is not newer in time, because
     * the server may run a later pre-release than the newest release. Without dates, any other version is newer.
     *
     * @param latest empty when the project has no release for this server
     */
    static UpdateResult modrinth(PluginInfo plugin, String hash, ModrinthClient.Version current, Optional<ModrinthClient.Version> latest) {
        if (latest.isEmpty()) return UpdateResult.noGameVersion(plugin.id(), plugin.version(), MODRINTH);
        var newest = latest.get();
        var same = newest.hashes().contains(hash) || (!newest.id().isEmpty() && newest.id().equals(current.id()));
        var notNewer = current.published().isPresent() && newest.published().isPresent()
            && !newest.published().get().isAfter(current.published().get());
        return same || notNewer ? UpdateResult.upToDate(plugin.id(), plugin.version(), MODRINTH)
            : UpdateResult.outdated(plugin.id(), plugin.version(), newest.label(), MODRINTH);
    }

    /**
     * Up to date when the hosted file is ours, or when the version names agree. Two different hosted files with
     * different names: outdated. When only the names can be compared (Hangar does not host the file, or ours could
     * not be read) and they differ, the name alone proves nothing (a free-form name, a newer development build): it
     * is outdated only when the release was published after our file was written, else the answer is unknown.
     *
     * @param sha256  of our jar, if it could be read
     * @param latest  empty when the project has no release for this server
     * @param jarTime when our jar was last modified, if it could be read
     */
    static UpdateResult hangar(PluginInfo plugin, Optional<String> sha256, Optional<HangarClient.Version> latest, Optional<Instant> jarTime) {
        if (latest.isEmpty()) return UpdateResult.noGameVersion(plugin.id(), plugin.version(), HANGAR);
        var newest = latest.get();
        var hashes = sha256.isPresent() && newest.sha256().isPresent();
        var sameFile = hashes && sha256.get().equalsIgnoreCase(newest.sha256().get());
        if (sameFile || sameVersion(newest.name(), plugin.version())) return UpdateResult.upToDate(plugin.id(), plugin.version(), HANGAR);
        var newer = newest.createdAt().isPresent() && jarTime.isPresent() && newest.createdAt().get().isAfter(jarTime.get());
        return hashes || newer ? UpdateResult.outdated(plugin.id(), plugin.version(), newest.name(), HANGAR)
            : UpdateResult.unknown(plugin.id(), plugin.version());
    }

    static boolean sameVersion(String a, String b) {
        return plain(a).equals(plain(b));
    }

    private static String plain(String version) {
        var text = version.strip().toLowerCase(Locale.ROOT);
        return text.startsWith("v") ? text.substring(1) : text;
    }
}
