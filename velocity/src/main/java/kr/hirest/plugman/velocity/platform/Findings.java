package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The places where each feature was found in one jar, turned into one finding per feature. The evidence names up to
 * three places and says how many more there are. Not thread safe.
 */
final class Findings {
    private static final int SHOWN = 3;

    private final Map<Feature, Set<String>> places = new EnumMap<>(Feature.class);
    private final Map<Feature, Support> support = new EnumMap<>(Feature.class);

    void add(Feature feature, Support level, String place) {
        places.computeIfAbsent(feature, key -> new LinkedHashSet<>()).add(place);
        support.putIfAbsent(feature, level);
    }

    boolean has(Feature feature) {
        return places.containsKey(feature);
    }

    List<FeatureFinding> list(PluginId plugin) {
        var result = new ArrayList<FeatureFinding>();
        places.forEach((feature, where) -> {
            var all = List.copyOf(where);
            var shown = String.join(", ", all.subList(0, Math.min(SHOWN, all.size())));
            result.add(new FeatureFinding(plugin, feature, support.get(feature),
                all.size() > SHOWN ? shown + " (+" + (all.size() - SHOWN) + " more)" : shown));
        });
        return List.copyOf(result);
    }
}
