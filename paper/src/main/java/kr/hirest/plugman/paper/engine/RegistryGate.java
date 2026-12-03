package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;

import java.util.List;

/** Decides about the registry handlers of a bootstrapper, before its plugin is constructed (contract K25). Main thread. */
public interface RegistryGate {
    /**
     * @return what is not applied
     * @throws LoadRefused to refuse the load
     */
    List<FeatureFinding> check(BootstrapContext context, PluginId id, OpOptions options) throws LoadRefused;
}
