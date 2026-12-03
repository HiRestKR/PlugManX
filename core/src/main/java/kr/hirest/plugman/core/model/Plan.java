package kr.hirest.plugman.core.model;

import kr.hirest.plugman.core.util.Copies;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What an operation would do. A jar may lie in the update folder: that file is what was inspected and fingerprinted.
 *
 * <p>The fingerprint covers the members (name, version, state, running path, chosen path, size, mtime), a hash of all
 * plugin names and states, and the config generation.
 *
 * @param targets the plugins that were asked for; empty for {@code all}, and for a plan that is refused because no target
 *                was found
 */
public record Plan(Op op, List<PluginId> targets, boolean all, OpOptions options, List<PluginId> unloadOrder,
                   List<PluginId> loadOrder, Map<PluginId, Path> jars, List<FeatureFinding> findings, List<Skip> skipped,
                   List<Reason> risks, Optional<Reason> refusal, String fingerprint) {
    public Plan {
        Objects.requireNonNull(op, "op");
        targets = Copies.list(targets, "targets");
        Objects.requireNonNull(options, "options");
        unloadOrder = Copies.list(unloadOrder, "unloadOrder");
        loadOrder = Copies.list(loadOrder, "loadOrder");
        jars = Copies.map(jars, "jars");
        findings = Copies.list(findings, "findings");
        skipped = Copies.list(skipped, "skipped");
        risks = Copies.list(risks, "risks");
        Objects.requireNonNull(refusal, "refusal");
        Objects.requireNonNull(fingerprint, "fingerprint");
        if (all && !targets.isEmpty()) throw new IllegalArgumentException("a plan for all has no targets, got " + targets);
        if (!all && targets.isEmpty() && refusal.isEmpty()) throw new IllegalArgumentException("a plan without a target must be refused");
    }
}
