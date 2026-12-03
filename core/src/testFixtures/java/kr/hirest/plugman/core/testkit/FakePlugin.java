package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.JarDescriptor;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * A plugin that exists only in tests. It is written to a real zip file, so copies of the file, hashes and the update
 * folder behave as they do with real jars. Equal plugins give equal bytes. Names must not contain a comma.
 */
public record FakePlugin(String name, String version, PluginKind kind, List<String> required, List<String> optional,
                         List<String> loadBefore, List<String> provides, List<String> commands, List<String> authors,
                         List<FeatureFinding> findings, int classVersion) {
    private static final String ENTRY = "fake-plugin.properties";
    private static final int NEWEST_CLASS_VERSION = 69;

    public static FakePlugin of(String name) {
        return new FakePlugin(name, "1.0", PluginKind.PAPER, List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(), List.of(), NEWEST_CLASS_VERSION);
    }

    public FakePlugin version(String version) {
        return new FakePlugin(name, version, kind, required, optional, loadBefore, provides, commands, authors, findings, classVersion);
    }

    public FakePlugin kind(PluginKind kind) {
        return new FakePlugin(name, version, kind, required, optional, loadBefore, provides, commands, authors, findings, classVersion);
    }

    public FakePlugin required(String... names) {
        return new FakePlugin(name, version, kind, List.of(names), optional, loadBefore, provides, commands, authors, findings, classVersion);
    }

    public FakePlugin optional(String... names) {
        return new FakePlugin(name, version, kind, required, List.of(names), loadBefore, provides, commands, authors, findings, classVersion);
    }

    public FakePlugin loadBefore(String... names) {
        return new FakePlugin(name, version, kind, required, optional, List.of(names), provides, commands, authors, findings, classVersion);
    }

    public FakePlugin provides(String... names) {
        return new FakePlugin(name, version, kind, required, optional, loadBefore, List.of(names), commands, authors, findings, classVersion);
    }

    public FakePlugin commands(String... labels) {
        return new FakePlugin(name, version, kind, required, optional, loadBefore, provides, List.of(labels), authors, findings, classVersion);
    }

    public FakePlugin authors(String... names) {
        return new FakePlugin(name, version, kind, required, optional, loadBefore, provides, commands, List.of(names), findings, classVersion);
    }

    /**
     * Adds a finding of the inspector.
     */
    public FakePlugin finding(Feature feature, Support support, String evidence) {
        var all = new ArrayList<>(findings);
        all.add(new FeatureFinding(id(), feature, support, evidence));
        return new FakePlugin(name, version, kind, required, optional, loadBefore, provides, commands, authors, List.copyOf(all), classVersion);
    }

    public FakePlugin classVersion(int classVersion) {
        return new FakePlugin(name, version, kind, required, optional, loadBefore, provides, commands, authors, findings, classVersion);
    }

    public PluginId id() {
        return new PluginId(name);
    }

    public JarDescriptor descriptor() {
        return new JarDescriptor(id(), version, kind, ids(required), ids(optional), ids(loadBefore),
            new LinkedHashSet<>(provides), "test." + name.replaceAll("\\W", "_") + ".Main", classVersion);
    }

    /**
     * Writes the jar, replacing a file that is there.
     */
    public Path write(Path file) {
        var values = new TreeMap<String, String>();
        values.put("name", name);
        values.put("version", version);
        values.put("kind", kind.name());
        values.put("required", String.join(",", required));
        values.put("optional", String.join(",", optional));
        values.put("loadBefore", String.join(",", loadBefore));
        values.put("provides", String.join(",", provides));
        values.put("commands", String.join(",", commands));
        values.put("authors", String.join(",", authors));
        values.put("classVersion", Integer.toString(classVersion));
        for (var i = 0; i < findings.size(); i++) {
            var finding = findings.get(i);
            values.put("finding." + i, finding.feature() + "," + finding.support() + "," + finding.evidence());
        }
        var text = values.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue() + "\n").collect(Collectors.joining());
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
                var entry = new ZipEntry(ENTRY);
                entry.setTimeLocal(LocalDateTime.of(2026, 1, 1, 0, 0));
                out.putNextEntry(entry);
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return file;
    }

    /**
     * Reads a jar that {@link #write} made.
     *
     * @throws IOException not readable, broken, or not such a jar
     */
    public static FakePlugin read(Path file) throws IOException {
        var values = new Properties();
        try (var zip = new ZipFile(file.toFile())) {
            var entry = zip.getEntry(ENTRY);
            if (entry == null) throw new ZipException(file.getFileName() + " has no " + ENTRY);
            try (var in = zip.getInputStream(entry)) {
                values.load(new StringReader(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            }
        }
        var id = new PluginId(values.getProperty("name"));
        var findings = new ArrayList<FeatureFinding>();
        for (String text; (text = values.getProperty("finding." + findings.size())) != null; ) {
            var parts = text.split(",", 3);
            findings.add(new FeatureFinding(id, Feature.valueOf(parts[0]), Support.valueOf(parts[1]), parts[2]));
        }
        return new FakePlugin(id.name(), values.getProperty("version"),
            PluginKind.valueOf(values.getProperty("kind")), names(values, "required"), names(values, "optional"),
            names(values, "loadBefore"), names(values, "provides"), names(values, "commands"), names(values, "authors"),
            List.copyOf(findings), Integer.parseInt(values.getProperty("classVersion")));
    }

    boolean tooNew() {
        return classVersion > NEWEST_CLASS_VERSION;
    }

    boolean answersTo(PluginId id) {
        return id().equals(id) || provides.stream().anyMatch(id.name()::equalsIgnoreCase);
    }

    Set<PluginId> ids(List<String> names) {
        return names.stream().map(PluginId::new).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static List<String> names(Properties values, String key) {
        return Arrays.stream(values.getProperty(key).split(",")).filter(part -> !part.isEmpty()).toList();
    }
}
