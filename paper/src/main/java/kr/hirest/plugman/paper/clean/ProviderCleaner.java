package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import kr.hirest.plugman.core.model.MessageKey;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Design step 12: removes the providers of the target from the server's provider storages, plugin and bootstrapper.
 * A provider is the target's when {@code getMeta()} is the target's meta object; two plugins of the same name never
 * match by name. The registered providers are the storage's live list, so {@code Iterator.remove()} is enough. A
 * failure is fatal: a left-over provider makes the next load of the name fail. Main thread.
 */
public final class ProviderCleaner implements CleanStep {
    private final Supplier<? extends Collection<? extends Iterable<?>>> storages;

    /**
     * @param storages the live lists of registered providers, each of {@code PluginProvider}
     */
    public ProviderCleaner(Supplier<? extends Collection<? extends Iterable<?>>> storages) {
        this.storages = Objects.requireNonNull(storages, "storages");
    }

    /** The plugin and bootstrapper storages of the server's launch handler. */
    public static ProviderCleaner live() {
        return new ProviderCleaner(() -> {
            var out = new ArrayList<Iterable<?>>();
            out.add(LaunchEntryPointHandler.INSTANCE.get(Entrypoint.PLUGIN).getRegisteredProviders());
            out.add(LaunchEntryPointHandler.INSTANCE.get(Entrypoint.BOOTSTRAPPER).getRegisteredProviders());
            return List.copyOf(out);
        });
    }

    @Override
    public String name() {
        return "providers";
    }

    @Override
    public boolean fatal() {
        return true;
    }

    @Override
    public void run(CleanRun run) {
        var removed = 0;
        for (var storage : storages.get()) {
            for (var it = storage.iterator(); it.hasNext(); ) {
                if (it.next() instanceof io.papermc.paper.plugin.provider.PluginProvider<?> provider && provider.getMeta() == run.target().meta()) {
                    it.remove();
                    removed++;
                }
            }
        }
        run.count(MessageKey.CLEAN_PROVIDERS, removed);
    }
}
