package kr.hirest.plugman.paper.command;

import io.papermc.paper.command.brigadier.PaperCommands;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventRunner;
import io.papermc.paper.plugin.lifecycle.event.registrar.RegistrarEventImpl;
import io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import kr.hirest.plugman.paper.check.Internals;

/**
 * {@link CommandEvents.Registrar} of the running server: the COMMANDS event is delivered to one owner only, through the
 * server's own runner, which skips every other handler before it runs. Main thread only.
 */
public final class ServerRegistrar implements CommandEvents.Registrar {
    private final Internals internals;

    public ServerRegistrar(Internals internals) {
        this.internals = internals;
    }

    @Override
    public boolean invalid() {
        return internals.commands().commandsInvalid();
    }

    @Override
    public void setValid() {
        PaperCommands.INSTANCE.setValid();
    }

    @Override
    public void invalidate() {
        PaperCommands.INSTANCE.invalidate();
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> ownerClass) {
        LifecycleEventRunner.INSTANCE.callEvent(
            (LifecycleEventType) LifecycleEvents.COMMANDS,
            new RegistrarEventImpl.ReloadableImpl(PaperCommands.INSTANCE, ownerClass, ReloadableRegistrarEvent.Cause.INITIAL),
            o -> o == owner);
    }
}
