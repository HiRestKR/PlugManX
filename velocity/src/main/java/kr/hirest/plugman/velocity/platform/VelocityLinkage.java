package kr.hirest.plugman.velocity.platform;

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.internals.PluginHandles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Finds the plugins that really use classes of another one. A class that plugin B resolved from the loader of plugin A
 * stays recorded in B's loader, so {@code B.findLoadedClass(name)} for every class name of A is non-null with A's loader
 * as the defining loader exactly when B uses that class, symbolically or through {@code Class.forName}. A copy of the
 * class that B holds itself (shaded) has B's own loader and does not count. Nothing is loaded and no plugin class is
 * linked, so the scan changes no state. Blind spots: classes reached only through {@code loadClass} and reflection,
 * and generated classes (found by the leak probe at best).
 *
 * <p>Runs async; the report holds only strings and ids.
 */
public final class VelocityLinkage implements Linkage {
    private static final int SHOWN = 3;

    private final PluginManager manager;
    private final PluginHandles plugins;
    private final ClassIndex index;
    private final Tasks tasks;

    public VelocityLinkage(PluginManager manager, PluginHandles plugins, ClassIndex index, Tasks tasks) {
        this.manager = manager;
        this.plugins = plugins;
        this.index = index;
        this.tasks = tasks;
    }

    @Override
    public CompletableFuture<LinkReport> users(PluginInfo target, Path runningJar, Collection<PluginInfo> candidates) {
        var future = new CompletableFuture<LinkReport>();
        try {
            tasks.async(() -> {
                try {
                    future.complete(scan(target, runningJar, candidates));
                } catch (Throwable e) {
                    future.completeExceptionally(e);
                }
            });
        } catch (Throwable e) {
            future.completeExceptionally(e);
        }
        return future;
    }

    private LinkReport scan(PluginInfo target, Path runningJar, Collection<PluginInfo> candidates) throws IOException {
        var users = new LinkedHashMap<PluginId, Link>();
        var risks = new ArrayList<Reason>();
        var targetLoader = loaderOf(target.id());
        if (targetLoader == null) return new LinkReport(users, risks);
        var names = index.has(target.id()) ? index.names(target.id()) : ClassIndex.namesIn(runningJar);
        var targetNames = new HashSet<>(names);
        for (var candidate : candidates) {
            if (candidate.id().equals(target.id()) || candidate.state() != PluginState.ENABLED) continue;
            var loader = loaderOf(candidate.id());
            if (loader == null || loader == targetLoader) continue;
            var used = new ArrayList<String>();
            for (var name : names) {
                var found = plugins.findLoadedClass(loader, name);
                if (found != null && found.getClassLoader() == targetLoader) used.add(name);
            }
            if (!used.isEmpty()) users.put(candidate.id(), new Link(evidence(used), true));
            if (index.names(candidate.id()).stream().anyMatch(targetNames::contains)) {
                risks.add(Reason.of(MessageKey.RISK_SHARED_CLASSES, target.id().name(), candidate.id().name()));
            }
        }
        return new LinkReport(users, risks);
    }

    /** The plugin class loader of a loaded plugin; null for a plugin that is not loaded or not loaded by one (the proxy itself). */
    private ClassLoader loaderOf(PluginId id) {
        Optional<PluginContainer> container = manager.getPlugin(id.name().toLowerCase(Locale.ROOT));
        var loader = container.flatMap(PluginContainer::getInstance).map(instance -> instance.getClass().getClassLoader()).orElse(null);
        return loader != null && plugins.isPluginLoader(loader) ? loader : null;
    }

    private static String evidence(List<String> used) {
        var shown = String.join(", ", used.subList(0, Math.min(SHOWN, used.size())));
        return used.size() > SHOWN ? shown + " (+" + (used.size() - SHOWN) + " more)" : shown;
    }
}
