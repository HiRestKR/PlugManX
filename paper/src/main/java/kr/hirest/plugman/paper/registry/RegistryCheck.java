package kr.hirest.plugman.paper.registry;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.registry.RegistryRefusedException.Kind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * Decides after bootstrap, and before the plugin is constructed, whether the registry entries of a plugin exist (contract
 * K25). Existing entries let the load go on; one whose value differs is reported as not applied. Missing entries refuse
 * the load, or with {@code --force} go to {@link ForcedRegistration}. Without {@code --force} nothing is ever written.
 * Main thread.
 */
public final class RegistryCheck {
    private final ComposeSource source;
    private final EncodedValues values;
    private final ForcedRegistration forced;

    RegistryCheck(ComposeSource source, EncodedValues values, ForcedRegistration forced) {
        this.source = Objects.requireNonNull(source, "source");
        this.values = Objects.requireNonNull(values, "values");
        this.forced = Objects.requireNonNull(forced, "forced");
    }

    /** The check on the running server. */
    public static RegistryCheck live(LifecycleHandlers handlers, ForcedRegistration forced) {
        return new RegistryCheck(ServerRegistries.live(handlers), EncodedValues.live(), forced);
    }

    /**
     * @param owner the bootstrap context of the plugin, with its handlers registered
     * @return what is not applied, and what was registered by force
     * @throws RegistryRefusedException to refuse the load; nothing was written, or it was undone
     */
    public List<FeatureFinding> check(BootstrapContext owner, PluginId id, OpOptions options) throws RegistryRefusedException {
        var different = new ArrayList<String>();
        var missing = new ArrayList<Recording<?>>();
        for (var recording : source.record(owner)) sort(recording, different, missing);
        var out = new ArrayList<FeatureFinding>();
        if (!different.isEmpty()) out.add(new FeatureFinding(id, Feature.REGISTRY, Support.WORKS, String.join(", ", different)));
        var changed = source.entryAddRegistries(owner);
        if (!changed.isEmpty()) out.add(new FeatureFinding(id, Feature.REGISTRY_MODIFY, Support.WORKS, String.join(", ", changed)));
        if (missing.isEmpty()) return out;
        if (!options.force()) {
            var keys = labels(missing);
            throw new RegistryRefusedException(Kind.MISSING_KEYS, keys, null, DataProblem.MISSING_KEYS, String.join(", ", keys));
        }
        out.addAll(forced.register(id, missing));
        return out;
    }

    private <M> void sort(Recording<M> recording, List<String> different, List<Recording<?>> missing) throws RegistryRefusedException {
        var seen = new HashSet<Object>();
        var absent = new ArrayList<RecordedEntry<M>>();
        for (var entry : recording.entries()) {
            if (!seen.add(entry.key())) {
                throw new RegistryRefusedException(Kind.DUPLICATE_KEY, List.of(entry.label()), null, DataProblem.DUPLICATE_KEY, entry.label());
            }
            var existing = recording.registry().getOptional(entry.key());
            if (existing.isEmpty()) absent.add(entry);
            else if (entry.value() == null || !values.same(recording.codec(), entry.value(), existing.get())) different.add(entry.label());
        }
        if (!absent.isEmpty()) missing.add(recording.with(absent));
    }

    static List<String> labels(List<Recording<?>> recordings) {
        var out = new ArrayList<String>();
        for (var recording : recordings) for (var entry : recording.entries()) out.add(entry.label());
        return out;
    }
}
