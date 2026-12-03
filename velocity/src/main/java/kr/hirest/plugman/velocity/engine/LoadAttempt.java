package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.plugin.PluginContainer;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.velocity.clean.CleanTarget;
import kr.hirest.plugman.velocity.internals.PluginHandles;

import java.net.URLClassLoader;

/** How far one load has come, so that a failure cleans exactly what is there. Lives for one load. Engine thread. */
final class LoadAttempt {
    final VelocityPreparedJar prepared;
    final VelocityPreparedJar.Contents contents;
    Class<?> main;
    PluginContainer container;
    LabelGuard guard;
    Step step = Step.LOAD;
    /** The main instance is registered for every event. */
    boolean live;
    /** The shutdown handlers of the main instance, once the init event was sent. */
    Teardown.Lifecycle lifecycle = Teardown.Lifecycle.NONE;

    LoadAttempt(VelocityPreparedJar prepared, VelocityPreparedJar.Contents contents) {
        this.prepared = prepared;
        this.contents = contents;
    }

    URLClassLoader loader() {
        return contents.loader();
    }

    CleanTarget target() {
        return CleanTarget.of(container);
    }

    /**
     * What the cleaners work on after a failure; the container of a plugin without an instance gets a stand-in.
     *
     * @return null when no code of the plugin can have run: there is nothing to clean but the class loader
     */
    CleanTarget targetAfterFailure(PluginHandles plugins) throws ReflectiveOperationException {
        if (container == null) return null;
        if (container.getInstance().isEmpty()) plugins.setInstance(container, Sentinel.in(main));
        return target();
    }
}
