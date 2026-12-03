package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Support;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import static kr.hirest.plugman.core.model.Reason.of;

/**
 * What the inspector found, turned into what the plan says: the support after {@code --data} and {@code --force}, the first
 * refusal (FORCE_ONLY needs {@code --force}), and the risk lines. A registry finding that WORKS means that its entries
 * exist since the running version was bootstrapped (K25): only a risk, the exact check follows during the load. Evidence
 * is written {@code Name: text}. Pure.
 */
final class FindingRules {
    /**
     * @param refusal the first finding that stops the operation
     */
    record Applied(List<FeatureFinding> findings, Optional<Reason> refusal, List<Reason> risks) {
        static final Applied NONE = new Applied(List.of(), Optional.empty(), List.of());
    }

    private FindingRules() {
    }

    static Applied apply(PluginId id, List<FeatureFinding> raw, OpOptions o) {
        var findings = new ArrayList<FeatureFinding>();
        var risks = new LinkedHashSet<Reason>();
        Reason refusal = null;
        var name = id.name();
        for (var finding : raw) {
            var support = support(finding, o);
            findings.add(new FeatureFinding(finding.plugin(), finding.feature(), support, finding.evidence()));
            if (refusal == null) refusal = refusal(name, finding, support, o);
            risk(name, finding, o).ifPresent(risks::add);
        }
        return new Applied(List.copyOf(findings), Optional.ofNullable(refusal), List.copyOf(risks));
    }

    private static Support support(FeatureFinding finding, OpOptions o) {
        var support = finding.support();
        return switch (finding.feature()) {
            case REGISTRY -> support == Support.REFUSED || support == Support.WORKS ? support
                : o.force() ? Support.FORCE_ONLY : Support.REFUSED;
            case TAGS, DATAPACK -> support == Support.WORKS || support == Support.NEEDS_DATA
                ? (o.data() ? Support.WORKS : Support.NEEDS_DATA) : support;
            default -> support == Support.NEEDS_DATA && o.data() ? Support.WORKS : support;
        };
    }

    private static Reason refusal(String name, FeatureFinding finding, Support support, OpOptions o) {
        if (finding.feature() == Feature.REGISTRY && support != Support.WORKS && !o.force()) return of(MessageKey.REFUSED_REGISTRY, name);
        if (support == Support.REFUSED) return of(MessageKey.REFUSED_RESTART_NEEDED, name, PlanReasons.feature(finding.feature()));
        // judged against the whole bundle by WorldGuardFlags
        if (support != Support.FORCE_ONLY || o.force() || finding.feature() == Feature.WORLDGUARD_FLAGS) return null;
        return finding.feature() == Feature.WORLD_GENERATOR
            ? of(MessageKey.REFUSED_WORLD_GENERATOR, name, finding.evidence())
            : of(MessageKey.REFUSED_FORCE_ONLY, name, PlanReasons.feature(finding.feature()));
    }

    private static Optional<Reason> risk(String name, FeatureFinding finding, OpOptions o) {
        return Optional.ofNullable(switch (finding.feature()) {
            case LOGIN_PATH -> of(MessageKey.RISK_LOGIN_PATH, name);
            case NATIVE_CODE -> of(MessageKey.RISK_NATIVE, name);
            case LIBRARY_LOADER -> of(MessageKey.RISK_LIBRARIES, name);
            case NETTY_HANDLER -> of(MessageKey.RISK_NETTY, name);
            case PACKET_REGISTRY -> of(MessageKey.RISK_PACKETS, name);
            case OWN_THREADS -> of(MessageKey.RISK_THREADS, name);
            case SHUTDOWN_HOOK -> of(MessageKey.RISK_SHUTDOWN_HOOK, name);
            case PERMISSION_PROVIDER -> of(MessageKey.RISK_PERMISSION_PROVIDER, name);
            case SERVICE_PROVIDER -> of(MessageKey.RISK_SERVICE, name);
            case REGISTRY_MODIFY -> of(MessageKey.RISK_REGISTRY_VALUES, name, finding.evidence());
            case DATAPACK_REGISTRY -> finding.support() == Support.WORKS ? of(MessageKey.RISK_REGISTRY_VALUES, name, finding.evidence()) : null;
            case REGISTRY -> finding.support() == Support.WORKS ? of(MessageKey.RISK_REGISTRY_VALUES, name, finding.evidence())
                : o.force() ? of(MessageKey.RISK_REGISTRY_STAYS, name) : null;
            case WORLD_GENERATOR -> o.force() ? of(MessageKey.RISK_WORLD_GENERATOR, name, finding.evidence()) : null;
            default -> null;
        });
    }
}
