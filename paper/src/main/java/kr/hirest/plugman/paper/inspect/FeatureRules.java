package kr.hirest.plugman.paper.inspect;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Support;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The rows of the support matrix, applied to what a jar says. Three groups of rules decide how far a reference counts:
 * <ul>
 * <li>registries, tags, data packs and bootstrap commands only when the bootstrapper can reach the class, because the
 * bootstrapper is the only place where they work (a plugin.yml plugin has none). A {@code pack.mcmeta} alone is no data
 * pack: the server reads only packs that {@code DATAPACK_DISCOVERY} hands over;
 * <li>commands, recipes, services, raw dispatchers, own threads and WorldGuard flags when the class can be reached from the main class, the
 * loader or the bootstrapper (own code; a shaded library that nothing reaches does not count);
 * <li>natives, netty, JDBC drivers and shutdown hooks in every class of the jar, shaded or not: a risk wherever it comes
 * from.
 * </ul>
 * Pure; the live registries are only asked about the JSON of a bundled data pack.
 */
final class FeatureRules {
    private static final int SHOWN = 3;
    private static final List<String> SERVER_PACKAGES = List.of("java/", "javax/", "jdk/", "io/papermc/", "org/bukkit/", "net/kyori/",
        "com/mojang/", "net/minecraft/", "org/spigotmc/", "com/destroystokyo/", "org/slf4j/", "com/google/", "it/unimi/");

    private final PluginDescriptors.Parsed descriptor;
    private final JarScan scan;
    private final LiveRegistries registries;
    private final boolean reloading;
    private final Map<Feature, Found> found = new EnumMap<>(Feature.class);
    private final Reach reach;
    private Set<String> bootReach = Set.of();

    private record Found(Support support, Set<String> places) {
    }

    private FeatureRules(PluginDescriptors.Parsed descriptor, JarScan scan, Op op, Optional<PluginInfo> running, LiveRegistries registries) {
        this.descriptor = descriptor;
        this.scan = scan;
        this.registries = registries;
        // K25: only a running paper plugin was bootstrapped, so only its registry entries exist already
        this.reloading = (op == Op.RELOAD || op == Op.RESTART || op == Op.ENABLE)
            && running.map(info -> info.kind() == PluginKind.PAPER).orElse(false);
        this.reach = new Reach(scan.classes());
    }

    /** The findings of a jar for {@code op}, in the order of {@link Feature}, each with up to three sorted places. */
    static List<FeatureFinding> evaluate(PluginDescriptors.Parsed descriptor, JarScan scan, Op op, Optional<PluginInfo> running,
                                         LiveRegistries registries) {
        var rules = new FeatureRules(descriptor, scan, op, running, registries);
        rules.bootstrapRules();
        rules.ownCodeRules();
        rules.anywhereRules();
        rules.descriptorRules();
        var list = new ArrayList<FeatureFinding>();
        rules.found.forEach((feature, f) -> list.add(new FeatureFinding(descriptor.id(), feature, f.support(), evidence(f.places()))));
        return List.copyOf(list);
    }

    /** At most three places, sorted, and how many more there are. */
    static String evidence(Collection<String> places) {
        var sorted = new TreeSet<>(places);
        var shown = String.join(", ", sorted.stream().limit(SHOWN).toList());
        return sorted.size() > SHOWN ? shown + " (+" + (sorted.size() - SHOWN) + " more)" : shown;
    }

    private void add(Feature feature, Support support, Collection<String> places) {
        if (places.isEmpty()) return;
        found.computeIfAbsent(feature, key -> new Found(support, new TreeSet<>())).places().addAll(places);
    }

    private void bootstrapRules() {
        if (descriptor.kind() != PluginKind.PAPER || descriptor.bootstrapper() == null) return;
        libraryBootstrapper().ifPresent(text -> add(Feature.LIBRARY_LOADER, Support.WORKS, List.of(text)));
        var boot = reach.from(List.of(internal(descriptor.bootstrapper())));
        var compose = classes(boot, Hit.REGISTRY_COMPOSE);
        var entryAdd = classes(boot, Hit.REGISTRY_ENTRY_ADD);
        add(Feature.REGISTRY, reloading ? Support.WORKS : Support.FORCE_ONLY,
            compose.isEmpty() ? compose : registryNames(boot, Hit.REGISTRY_COMPOSE, compose));
        add(Feature.REGISTRY_MODIFY, reloading ? Support.WORKS : Support.REFUSED,
            entryAdd.isEmpty() ? entryAdd : registryNames(boot, Hit.REGISTRY_ENTRY_ADD, entryAdd));
        add(Feature.TAGS, Support.NEEDS_DATA, classes(boot, Hit.TAGS));
        add(Feature.COMMANDS_BOOTSTRAP, Support.WORKS, classes(boot, Hit.COMMANDS_EVENT));
        bootReach = boot;
        var discovery = classes(boot, Hit.DATAPACK_EVENT);
        if (discovery.isEmpty()) return;
        add(Feature.DATAPACK, Support.NEEDS_DATA, discovery);
        add(Feature.DATAPACK, Support.NEEDS_DATA, entries(name -> name.equals("pack.mcmeta") || name.endsWith("/pack.mcmeta")));
        dataPackRegistries();
    }

    /**
     * Fixed-registry JSON of a bundled data pack: the server never reads it again, so it only works when the live registry
     * holds every entry already (the values are not applied again). Otherwise it needs a restart.
     */
    private void dataPackRegistries() {
        var missing = new TreeSet<String>();
        var complete = new TreeSet<String>();
        var any = false;
        var oneComplete = false;
        for (var pack : JarFacts.packs(scan.packMeta(), scan.entries(), registries.dataPackFormat())) {
            var lacking = new TreeSet<String>();
            var present = new TreeSet<String>();
            for (var json : pack.json()) (registries.has(json.registry(), json.key()) ? present : lacking).add(json.label());
            any = true;
            missing.addAll(lacking);
            if (lacking.isEmpty()) {
                oneComplete = true;
                complete.addAll(present);
            }
        }
        if (!any) return;
        // the plugin hands over one of several packs; as long as one of them is complete the others may be the inactive ones
        if (oneComplete) add(Feature.DATAPACK_REGISTRY, Support.WORKS, complete);
        else add(Feature.DATAPACK_REGISTRY, Support.REFUSED, missing);
    }

    /** The registry fields that the classes with {@code hit} use; all fields of the reachable classes when those use none. */
    private Collection<String> registryNames(Set<String> within, Hit hit, Collection<String> classNames) {
        var own = new TreeSet<String>();
        var all = new TreeSet<String>();
        for (var name : within) {
            var facts = scan.classes().get(name);
            all.addAll(facts.registries());
            if (facts.hits().contains(hit)) own.addAll(facts.registries());
        }
        return !own.isEmpty() ? own : !all.isEmpty() ? all : classNames;
    }

    /**
     * A bootstrapper or one of its supertypes that the jar does not hold comes from a library of the plugin loader, which
     * is not read: what it registers is unknown.
     */
    private Optional<String> libraryBootstrapper() {
        var inJar = new HashSet<String>();
        for (var entry : scan.entries()) if (entry.endsWith(".class")) inJar.add(entry.substring(0, entry.length() - ".class".length()));
        var start = internal(descriptor.bootstrapper());
        var missing = new TreeSet<String>();
        var seen = new HashSet<String>(Set.of(start));
        var queue = new java.util.ArrayDeque<>(List.of(start));
        while (!queue.isEmpty()) {
            var name = queue.poll();
            if (!inJar.contains(name)) {
                if (name.equals(start) || !serverType(name)) missing.add(name.replace('/', '.'));
                continue;
            }
            var facts = scan.classes().get(name);
            if (facts != null) for (var type : facts.supers()) if (seen.add(type)) queue.add(type);
        }
        return missing.isEmpty() ? Optional.empty()
            : Optional.of("bootstrapper " + missing.first() + " comes from a library: registries, tags and data packs unknown");
    }

    private static boolean serverType(String internal) {
        for (var prefix : SERVER_PACKAGES) if (internal.startsWith(prefix)) return true;
        return false;
    }

    private void ownCodeRules() {
        var plugin = reach.from(List.of(internal(descriptor.main())));
        var own = new HashSet<>(plugin);
        own.addAll(bootReach);
        if (descriptor.loader() != null) own.addAll(reach.from(List.of(internal(descriptor.loader()))));
        add(Feature.COMMANDS_PLUGIN, Support.WORKS, classes(plugin, Hit.COMMANDS_EVENT));
        add(Feature.COMMANDS_PLUGIN, Support.WORKS, classes(plugin, Hit.REGISTER_COMMAND));
        add(Feature.RAW_COMMANDS, Support.WORKS, classes(own, Hit.RAW_COMMANDS));
        add(Feature.RECIPES, Support.WORKS, classes(own, Hit.RECIPES));
        add(Feature.SERVICE_PROVIDER, Support.WORKS, classes(own, Hit.SERVICES));
        add(Feature.OWN_THREADS, Support.WORKS, classes(own, Hit.THREADS));
        // WorldGuard itself registers its flags before it closes the registry
        var worldGuard = scan.entries().contains(ClassScanner.FLAG_REGISTRY + ".class");
        if (!worldGuard) flags(own);
    }

    /** A shaded WorldGuard wrapper has a method for flags that may never be called: then they are only possible. */
    private void flags(Set<String> own) {
        var starts = new ArrayList<>(List.of(internal(descriptor.main())));
        if (descriptor.loader() != null) starts.add(internal(descriptor.loader()));
        if (!bootReach.isEmpty()) starts.add(internal(descriptor.bootstrapper()));
        var hits = classes(own, Hit.WORLDGUARD_FLAGS);
        if (classes(reach.named(starts), Hit.WORLDGUARD_FLAGS).isEmpty()) add(Feature.WORLDGUARD_FLAGS_POSSIBLE, Support.WORKS, hits);
        else add(Feature.WORLDGUARD_FLAGS, Support.FORCE_ONLY, hits);
    }

    private void anywhereRules() {
        var all = scan.classes().keySet();
        add(Feature.NATIVE_CODE, Support.WORKS, classes(all, Hit.NATIVE));
        add(Feature.NATIVE_CODE, Support.WORKS, entries(name -> name.endsWith(".so") || name.endsWith(".dll") || name.endsWith(".dylib")
            || name.endsWith(".jnilib")));
        add(Feature.NETTY_HANDLER, Support.WORKS, classes(all, Hit.NETTY));
        add(Feature.JDBC_DRIVER, Support.WORKS, classes(all, Hit.JDBC));
        add(Feature.JDBC_DRIVER, Support.WORKS, entries(name -> name.equals("META-INF/services/java.sql.Driver")));
        add(Feature.SHUTDOWN_HOOK, Support.WORKS, classes(all, Hit.SHUTDOWN));
    }

    private void descriptorRules() {
        var libraries = new TreeSet<String>();
        descriptor.libraries().forEach(library -> libraries.add("libraries " + library));
        if (descriptor.loader() != null) libraries.add("loader " + descriptor.loader());
        add(Feature.LIBRARY_LOADER, Support.WORKS, libraries);
        if (descriptor.openClassloader()) add(Feature.OPEN_CLASSLOADER, Support.WORKS, List.of("has-open-classloader"));
        add(Feature.COMMAND_OVERRIDE, Support.WORKS, descriptor.commands().stream().filter(JarFacts::isVanillaLabel).toList());
    }

    /** Dotted names of the classes in {@code within} that have {@code hit}. */
    private List<String> classes(Collection<String> within, Hit hit) {
        var names = new ArrayList<String>();
        for (var name : within) {
            var facts = scan.classes().get(name);
            if (facts != null && facts.hits().contains(hit)) names.add(name.replace('/', '.'));
        }
        return names;
    }

    private List<String> entries(Predicate<String> filter) {
        return scan.entries().stream().filter(filter).toList();
    }

    private static Collection<String> or(Collection<String> first, Collection<String> second) {
        return first.isEmpty() ? second : first;
    }

    private static String internal(String dotted) {
        return dotted.replace('.', '/');
    }
}
