package kr.hirest.plugman.velocity.platform;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.plugin.meta.PluginDependency;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * What is installed, as {@link PluginInfo}: the plugin containers of the proxy, which are always ENABLED, and the plugins
 * that were taken down but stay listed as DISABLED. A DISABLED entry is remembered as strings only, so it cannot keep a
 * class loader alive. Velocity ids are lower case; lookups ignore case anyway. Engine thread, except {@link #loadedAt}
 * and {@link #isProtected}.
 */
public final class PluginInfos {
    /** Version of a plugin that declares none. */
    public static final String UNKNOWN_VERSION = "unknown";
    /** Ids that PlugManX never touches whatever the config says: itself, its predecessors and the proxy. */
    static final Set<String> OWN_IDS = Set.of("plugmanvelocity", "plugmanx", "plugman", "velocity");

    /** A plugin that is taken down but listed: strings only. */
    public record Remembered(String id, String version, String jar, List<String> authors, String description,
                             List<String> required, List<String> optional, List<String> provides, List<String> commands) {
        public Remembered {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(jar, "jar");
            Objects.requireNonNull(description, "description");
            authors = List.copyOf(authors);
            required = List.copyOf(required);
            optional = List.copyOf(optional);
            provides = List.copyOf(provides);
            commands = List.copyOf(commands);
        }

        static Remembered of(PluginInfo info) {
            return new Remembered(info.id().name(), info.version(), info.jar().toString(), info.authors(), info.description(),
                names(info.required()), names(info.optional()), List.copyOf(info.provides()), info.commands());
        }

        private static List<String> names(Set<PluginId> ids) {
            return ids.stream().map(PluginId::name).toList();
        }
    }

    private final PluginManager manager;
    private final CommandManager commands;
    private final Supplier<Collection<String>> ignored;
    private final Path proxyJar;
    private final Instant started;
    private final Map<String, Remembered> remembered = new ConcurrentHashMap<>();
    private final Map<PluginId, Instant> loaded = new ConcurrentHashMap<>();

    /**
     * @param ignored  the plugin names of the config's {@code ignored-plugins}, read at each call
     * @param proxyJar the jar of the proxy, shown as the jar of the virtual {@code velocity} plugin
     * @param started  what {@link #loadedAt} says for a plugin that PlugManX did not load
     */
    public PluginInfos(PluginManager manager, CommandManager commands, Supplier<Collection<String>> ignored, Path proxyJar,
                       Instant started) {
        this.manager = Objects.requireNonNull(manager, "manager");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.ignored = Objects.requireNonNull(ignored, "ignored");
        this.proxyJar = Objects.requireNonNull(proxyJar, "proxyJar");
        this.started = Objects.requireNonNull(started, "started");
    }

    /** Every plugin: the loaded ones in proxy order, then the DISABLED ones by id. */
    public List<PluginInfo> all() {
        var owners = commandsByObject();
        var result = new ArrayList<PluginInfo>();
        var seen = new HashSet<PluginId>();
        for (var container : manager.getPlugins()) {
            var info = info(container, owners.getOrDefault(container, List.of()));
            result.add(info);
            seen.add(info.id());
        }
        remembered.values().stream().sorted(java.util.Comparator.comparing(Remembered::id))
            .filter(entry -> !seen.contains(new PluginId(entry.id()))).map(this::disabled).forEach(result::add);
        return List.copyOf(result);
    }

    /** The plugin with this id (a provided name is not an id), loaded or DISABLED. */
    public Optional<PluginInfo> find(PluginId id) {
        var key = id.name().toLowerCase(Locale.ROOT);
        var container = manager.getPlugin(key).filter(c -> c.getDescription().getId().equalsIgnoreCase(id.name()));
        if (container.isPresent()) {
            return Optional.of(info(container.get(), commandsByObject().getOrDefault(container.get(), List.of())));
        }
        return Optional.ofNullable(remembered.get(key)).map(this::disabled);
    }

    /** Lists {@code info} as DISABLED from now on, from the strings of it. A loaded plugin of that id wins over it. */
    public void remember(PluginInfo info) {
        remembered.put(info.id().name().toLowerCase(Locale.ROOT), Remembered.of(info));
    }

    /** Drops a DISABLED entry; false if there was none. */
    public boolean forget(PluginId id) {
        return remembered.remove(id.name().toLowerCase(Locale.ROOT)) != null;
    }

    /** Whether PlugManX never touches this plugin: its own ids and the {@code ignored-plugins} of the config. Any thread. */
    public boolean isProtected(PluginId id) {
        var name = id.name().toLowerCase(Locale.ROOT);
        return OWN_IDS.contains(name) || ignored.get().stream().anyMatch(configured -> configured.equalsIgnoreCase(name));
    }

    /** Records when PlugManX loaded a plugin. Any thread. */
    public void markLoaded(PluginId id, Instant at) {
        loaded.put(id, Objects.requireNonNull(at, "at"));
    }

    /** When the plugin was loaded; the start of PlugManX for one it did not load. Any thread. */
    public Instant loadedAt(PluginId id) {
        return loaded.getOrDefault(id, started);
    }

    private PluginInfo info(PluginContainer container, List<String> aliases) {
        var d = container.getDescription();
        var id = new PluginId(d.getId());
        var required = new HashSet<PluginId>();
        var optional = new HashSet<PluginId>();
        for (PluginDependency dependency : d.getDependencies()) {
            (dependency.isOptional() ? optional : required).add(new PluginId(dependency.getId()));
        }
        return new PluginInfo(id, d.getVersion().filter(v -> !v.isBlank()).orElse(UNKNOWN_VERSION), PluginKind.VELOCITY,
            PluginState.ENABLED, isProtected(id), List.copyOf(d.getAuthors()), d.getDescription().orElse(""),
            d.getSource().orElse(proxyJar), required, optional, Set.of(), Set.copyOf(d.getProvidedIds()), aliases);
    }

    private PluginInfo disabled(Remembered r) {
        var id = new PluginId(r.id());
        return new PluginInfo(id, r.version(), PluginKind.VELOCITY, PluginState.DISABLED, isProtected(id), r.authors(),
            r.description(), Path.of(r.jar()), ids(r.required()), ids(r.optional()), Set.of(), Set.copyOf(r.provides()),
            r.commands());
    }

    private static Set<PluginId> ids(List<String> names) {
        return names.stream().map(PluginId::new).collect(Collectors.toSet());
    }

    /** Aliases of the registered commands by the container whose plugin object they belong to; commands without a plugin belong to none. */
    private Map<PluginContainer, List<String>> commandsByObject() {
        var owners = new IdentityHashMap<Object, PluginContainer>();
        for (var container : manager.getPlugins()) {
            owners.put(container, container);
            container.getInstance().ifPresent(instance -> owners.put(instance, container));
        }
        var result = new IdentityHashMap<PluginContainer, List<String>>();
        for (var alias : commands.getAliases()) {
            var meta = commands.getCommandMeta(alias);
            var owner = meta == null || meta.getPlugin() == null ? null : owners.get(meta.getPlugin());
            if (owner != null) result.computeIfAbsent(owner, key -> new ArrayList<>()).add(alias);
        }
        result.values().forEach(list -> list.sort(null));
        return result;
    }
}
