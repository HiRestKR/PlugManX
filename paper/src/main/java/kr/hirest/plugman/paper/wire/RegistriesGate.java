package kr.hirest.plugman.paper.wire;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.engine.LoadRefused;
import kr.hirest.plugman.paper.engine.RegistryGate;
import kr.hirest.plugman.paper.registry.RegistryCheck;
import kr.hirest.plugman.paper.registry.RegistryRefusedException;

import java.util.List;
import java.util.Objects;

/** The registry check as the engine asks for it. Main thread. */
final class RegistriesGate implements RegistryGate {
    private final RegistryCheck check;
    private final DataProblem.Texts texts;

    RegistriesGate(RegistryCheck check, DataProblem.Texts texts) {
        this.check = Objects.requireNonNull(check, "check");
        this.texts = Objects.requireNonNull(texts, "texts");
    }

    @Override
    public List<FeatureFinding> check(BootstrapContext context, PluginId id, OpOptions options) throws LoadRefused {
        try {
            return check.check(context, id, options);
        } catch (RegistryRefusedException e) {
            throw new LoadRefused(e.text(texts), e.residues());
        }
    }
}
