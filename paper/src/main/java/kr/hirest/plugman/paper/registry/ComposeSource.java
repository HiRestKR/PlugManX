package kr.hirest.plugman.paper.registry;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import kr.hirest.plugman.paper.registry.RegistryRefusedException.Kind;

import java.util.List;

/** The registry handlers of one bootstrapper. {@link ServerRegistries} is the only form that touches the server. */
interface ComposeSource {
    /**
     * Runs the compose handlers of this owner and of nobody else. Nothing is written.
     *
     * @throws RegistryRefusedException {@link Kind#HANDLER_FAILED}
     */
    List<Recording<?>> record(BootstrapContext owner) throws RegistryRefusedException;

    /** Names of the registries whose existing entries this owner wants to change. Runs no handler. */
    List<String> entryAddRegistries(BootstrapContext owner);
}
