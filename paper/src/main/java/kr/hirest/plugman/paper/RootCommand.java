package kr.hirest.plugman.paper;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import kr.hirest.plugman.core.command.CommandRouter;
import org.bukkit.command.CommandSender;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * {@code /plugman} on the router of core. Hidden from players without {@code plugman.help}. Before core is there, and
 * after it was closed, it does nothing.
 */
final class RootCommand implements BasicCommand {
    static final String LABEL = "plugman";
    static final List<String> ALIASES = List.of("plm");

    private final Supplier<Optional<CommandRouter>> router;

    RootCommand(Supplier<Optional<CommandRouter>> router) {
        this.router = Objects.requireNonNull(router, "router");
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        router.get().ifPresent(core -> core.execute(new SenderActor(source.getSender()), LABEL, args));
    }

    /** The server gives no word at all for an empty line; core wants the word that is being typed. */
    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        var words = args.length == 0 ? new String[]{""} : args;
        return router.get().map(core -> core.suggest(new SenderActor(source.getSender()), words)).orElse(List.of());
    }

    @Override
    public boolean canUse(CommandSender sender) {
        return CommandRouter.canUse(new SenderActor(sender));
    }
}
