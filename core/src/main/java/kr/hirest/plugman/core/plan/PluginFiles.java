package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import kr.hirest.plugman.core.platform.InvalidPluginException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.zip.ZipException;

/**
 * The jars that could be loaded. {@link #scan} looks at the top level of the plugins folder and of the update folder
 * only, and never throws: a file that cannot be read becomes an entry with a problem. {@link #choose} and {@link #find}
 * decide on a scan result without touching the disk. Descriptors are cached by size and modification time, a damaged zip
 * too; a file that could not be read is tried again by the next scan.
 *
 * <p>{@link #scan} reads files: call it off the main thread. Everything else is any thread.
 */
public final class PluginFiles {
    /**
     * Newest class file version this JVM runs: Java 25.
     */
    static final int MAX_CLASS_VERSION = 69;

    private static final Logger LOG = LoggerFactory.getLogger(PluginFiles.class);
    private static final Comparator<Path> BY_NAME =
        Comparator.comparing((Path p) -> p.getFileName().toString().toLowerCase(Locale.ROOT)).thenComparing(Path::toString);

    private record Cached(long size, long modified, Optional<JarDescriptor> descriptor, Optional<Reason> problem, boolean keep) {
    }

    private final Platform platform;
    private final Map<Path, Cached> cache = new ConcurrentHashMap<>();
    private volatile List<JarFileInfo> last = List.of();
    private volatile Set<String> loaded = Set.of();
    private volatile List<String> loadable = List.of();

    public PluginFiles(Platform platform) {
        this.platform = Objects.requireNonNull(platform, "platform");
    }

    /**
     * Reads both folders. Files that are no regular file, or do not end in {@code .jar}, are not listed.
     */
    public List<JarFileInfo> scan() {
        var found = new ArrayList<JarFileInfo>();
        list(platform.pluginsDirectory(), false, found);
        platform.updateDirectory().ifPresent(dir -> list(dir, true, found));
        var result = List.copyOf(found);
        cache.keySet().retainAll(result.stream().map(JarFileInfo::path).collect(Collectors.toSet()));
        last = result;
        publish();
        return result;
    }

    /**
     * Scans on an async task, so that {@link #loadableNames} stays current.
     */
    public void refresh() {
        platform.tasks().async(this::scan);
    }

    /**
     * Names to offer for {@code load}: the plugin name of every readable jar in the plugins folder, the file name without
     * {@code .jar} for the others, without the plugins that were noted as loaded. As of the last scan; no I/O.
     */
    public List<String> loadableNames() {
        return loadable;
    }

    /**
     * Plugins that are listed now. They are left out of {@link #loadableNames}.
     */
    public void noteLoaded(Collection<PluginId> ids) {
        loaded = ids.stream().map(id -> id.name().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        publish();
    }

    /**
     * The jar for a plugin that is listed: a file in the update folder wins over one in the plugins folder. A file in the
     * update folder is meant for the plugin when its descriptor says so, or when it has the file name of the running jar.
     * In the plugins folder the files whose descriptor has the plugin's name count, and the file of the running jar,
     * whatever is in it now: a broken one must not make way for an older copy without a word.
     */
    public Choice choose(List<JarFileInfo> scanned, PluginId id, Path runningJar) {
        var runningName = runningJar.getFileName().toString();
        var updates = scanned.stream().filter(JarFileInfo::update)
            .filter(file -> named(file, id) || file.fileName().equalsIgnoreCase(runningName)).toList();
        if (!updates.isEmpty()) return one(updates, id);
        var inPlugins = scanned.stream()
            .filter(file -> !file.update() && (named(file, id) || sameFile(file.path(), runningJar))).toList();
        if (inPlugins.isEmpty()) return new Choice.Refused(new Reason(MessageKey.REFUSED_JAR_MISSING, List.of(id.name())));
        return one(inPlugins, id);
    }

    /**
     * The jar for {@code load}: a file of the plugins folder, by file name (with or without {@code .jar}; directories
     * in front are ignored) or else by plugin name. The update folder is not used.
     */
    public Choice find(List<JarFileInfo> scanned, String nameOrFile) {
        var wanted = lastSegment(nameOrFile.trim());
        var files = scanned.stream().filter(file -> !file.update()).toList();
        var byFile = files.stream().filter(file -> file.fileName().equalsIgnoreCase(wanted)
            || file.fileName().equalsIgnoreCase(wanted + ".jar")).toList();
        if (!byFile.isEmpty()) return one(byFile, null);
        var byName = files.stream().filter(file -> file.id().map(id -> id.name().equalsIgnoreCase(wanted)).orElse(false)).toList();
        if (!byName.isEmpty()) return one(byName, null);
        return new Choice.Refused(new Reason(MessageKey.LOAD_CANNOT_FIND, List.of(wanted)));
    }

    private static boolean named(JarFileInfo file, PluginId id) {
        return file.id().map(id::equals).orElse(false);
    }

    private static Choice one(List<JarFileInfo> candidates, PluginId expected) {
        if (candidates.size() > 1) {
            var names = candidates.stream().map(JarFileInfo::fileName).collect(Collectors.joining(", "));
            return new Choice.Refused(new Reason(MessageKey.REFUSED_DUPLICATE_JAR, List.of(names)));
        }
        return validate(candidates.get(0), expected);
    }

    private static Choice validate(JarFileInfo file, PluginId expected) {
        if (file.descriptor().isEmpty()) return new Choice.Invalid(file, file.problem().orElseThrow());
        var found = file.descriptor().get().id();
        if (expected != null && !found.equals(expected)) {
            return new Choice.Refused(new Reason(MessageKey.REFUSED_NAME_MISMATCH, List.of(expected.name(), found.name())));
        }
        return file.problem().<Choice>map(problem -> new Choice.Invalid(file, problem)).orElseGet(() -> new Choice.Found(file));
    }

    private static boolean sameFile(Path a, Path b) {
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    private static String lastSegment(String text) {
        return text.substring(Math.max(text.lastIndexOf('/'), text.lastIndexOf('\\')) + 1);
    }

    private void list(Path dir, boolean update, List<JarFileInfo> found) {
        List<Path> files;
        try (var stream = Files.list(dir)) {
            files = stream.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).sorted(BY_NAME).toList();
        } catch (NoSuchFileException e) {
            return;
        } catch (IOException | RuntimeException e) {
            LOG.warn("Cannot list {}", dir, e);
            return;
        }
        for (var file : files) info(file, update).ifPresent(found::add);
    }

    private Optional<JarFileInfo> info(Path file, boolean update) {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class);
        } catch (IOException | RuntimeException e) {
            return Optional.of(new JarFileInfo(file, update, 0, 0, Optional.empty(),
                Optional.of(new Reason(MessageKey.REASON_UNREADABLE, List.of()))));
        }
        if (!attributes.isRegularFile()) return Optional.empty();
        var size = attributes.size();
        var modified = attributes.lastModifiedTime().toMillis();
        var cached = cache.get(file);
        if (cached == null || cached.size() != size || cached.modified() != modified) {
            cached = read(file, size, modified);
            if (cached.keep()) cache.put(file, cached);
            else cache.remove(file);
        }
        return Optional.of(new JarFileInfo(file, update, size, modified, cached.descriptor(), cached.problem()));
    }

    private Cached read(Path file, long size, long modified) {
        try {
            var descriptor = platform.inspector().descriptor(file);
            var tooNew = descriptor.classVersion() > MAX_CLASS_VERSION;
            return new Cached(size, modified, Optional.of(descriptor), tooNew
                ? Optional.of(new Reason(MessageKey.REASON_CLASS_VERSION,
                List.of(Integer.toString(descriptor.classVersion()), Integer.toString(MAX_CLASS_VERSION))))
                : Optional.empty(), true);
        } catch (ZipException e) {
            return new Cached(size, modified, Optional.empty(), Optional.of(new Reason(MessageKey.REASON_DAMAGED, List.of())), true);
        } catch (InvalidPluginException e) {
            return new Cached(size, modified, Optional.empty(), Optional.of(new Reason(MessageKey.REASON_BAD_DESCRIPTOR, List.of(e.getMessage()))), true);
        } catch (IOException e) {
            return unread(size, modified, new Reason(MessageKey.REASON_UNREADABLE, List.of()));
        } catch (Throwable e) {
            LOG.warn("Cannot read the descriptor of {}", file, e);
            return unread(size, modified, new Reason(MessageKey.REASON_BAD_DESCRIPTOR, List.of(PlanReasons.text(e))));
        }
    }

    private static Cached unread(long size, long modified, Reason problem) {
        return new Cached(size, modified, Optional.empty(), Optional.of(problem), false);
    }

    private void publish() {
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (var file : last) {
            if (file.update()) continue;
            var name = file.id().map(PluginId::name).orElseGet(() -> file.fileName().substring(0, file.fileName().length() - 4));
            if (!name.isBlank() && !loaded.contains(name.toLowerCase(Locale.ROOT))) names.add(name);
        }
        loadable = List.copyOf(names);
    }
}
