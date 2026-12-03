package kr.hirest.plugman.velocity.internals;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.platform.SelfCheck;

import java.util.ArrayList;
import java.util.Optional;

/**
 * The only place that decides whether {@link VelocityInternals} and the registry swap are loaded: they are touched when
 * the self-check is ok and never otherwise, so a proxy that lacks an internal is left untouched and gets a message and
 * not a {@link NoClassDefFoundError}. Any thread; in production the start thread of the proxy.
 */
public final class InternalsGate {
    private InternalsGate() {
    }

    /**
     * What the self-check found and, when it is ok, the resolved internals with the registries swapped. A required
     * member that passed by name but cannot be reached by a handle, or a required swap that fails, turns the result
     * into a failed one that names it; the proxy is then unchanged. Optional swaps that were not done, and a failed probe of the
     * captured values of commands without a plugin, are listed in {@code missingOptional}.
     */
    public record Opened(SelfCheck selfCheck, Optional<VelocityInternals> internals) {
    }

    public static Opened open(SelfCheck check, ProxyServer server, ClassLoader proxy) {
        if (!check.ok()) return new Opened(check, Optional.empty());
        VelocityInternals internals;
        try {
            internals = VelocityInternals.resolve(proxy);
        } catch (MissingInternalException e) {
            return new Opened(failed(check, e.member() + ": cannot be reached" + (e.getCause() == null ? "" : " (" + e.getCause() + ")")),
                Optional.empty());
        }
        var swaps = ConcurrentRegistries.install(internals, server.getPluginManager(), server.getChannelRegistrar(), server.getEventManager());
        if (!swaps.ok()) return new Opened(failed(check, swaps.problems().toArray(String[]::new)), Optional.empty());
        var optional = new ArrayList<>(check.missingOptional());
        optional.addAll(swaps.notSwapped());
        CapturedCheck.problem(internals).ifPresent(problem -> optional.add("command owner: " + problem));
        return new Opened(new SelfCheck(true, check.missingRequired(), optional, check.verifiedAgainst()), Optional.of(internals));
    }

    private static SelfCheck failed(SelfCheck check, String... problems) {
        var missing = new ArrayList<>(check.missingRequired());
        missing.addAll(java.util.List.of(problems));
        return new SelfCheck(false, missing, check.missingOptional(), check.verifiedAgainst());
    }
}
