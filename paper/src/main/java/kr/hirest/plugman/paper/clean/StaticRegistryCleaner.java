package kr.hirest.plugman.paper.clean;

import io.papermc.paper.network.ChannelInitializeListenerHolder;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.MiscInternals;
import net.kyori.adventure.translation.GlobalTranslator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.logging.Handler;
import java.util.logging.LogManager;

/**
 * The JVM-wide registries that plugins fill and nothing cleans, one step each: network channel initialisers, the
 * configuration serialization aliases, the global translator sources, and the log handlers on any logger. Each removes
 * only what the target's loaders defined (or, for a translator, what its namespace names). Main thread.
 */
public final class StaticRegistryCleaner {
    private StaticRegistryCleaner() {
    }

    /** The four steps, in this order. */
    public static List<CleanStep> steps(MiscInternals misc) {
        Objects.requireNonNull(misc, "misc");
        return List.of(channelInitializers(), serialization(misc), translators(), logHandlers());
    }

    /** Channel initialize listeners, found by the class of the listener. */
    public static CleanStep channelInitializers() {
        return step("channel-initializers", run -> {
            var removed = 0;
            for (var entry : new ArrayList<>(ChannelInitializeListenerHolder.getListeners().entrySet())) {
                if (!run.target().classOwned(entry.getValue())) continue;
                ChannelInitializeListenerHolder.removeListener(entry.getKey());
                removed++;
            }
            run.count(MessageKey.CLEAN_CHANNEL_INITIALIZERS, removed);
        });
    }

    /** Serialization aliases whose class the target defined. */
    public static CleanStep serialization(MiscInternals misc) {
        return step("serialization", run -> {
            var aliases = misc.serializationAliases();
            var before = aliases.size();
            aliases.values().removeIf(type -> run.target().ownsClass(type));
            run.count(MessageKey.CLEAN_SERIALIZATION, before - aliases.size());
        });
    }

    /** Translator sources defined by the target or named in its namespace. */
    public static CleanStep translators() {
        return step("translators", run -> {
            var translator = GlobalTranslator.translator();
            var namespace = run.target().meta().namespace();
            var removed = 0;
            var sources = new ArrayList<net.kyori.adventure.translation.Translator>();
            translator.sources().forEach(sources::add);
            for (var source : sources) {
                if (!run.target().classOwned(source) && !namespace.equals(source.name().namespace())) continue;
                if (translator.removeSource(source)) removed++;
            }
            run.count(MessageKey.CLEAN_TRANSLATORS, removed);
        });
    }

    /** Handlers of any java.util.logging logger whose class the target defined. */
    public static CleanStep logHandlers() {
        return step("log-handlers", run -> {
            var removed = 0;
            for (var name : Collections.list(LogManager.getLogManager().getLoggerNames())) {
                var logger = LogManager.getLogManager().getLogger(name);
                if (logger == null) continue;
                for (Handler handler : logger.getHandlers()) {
                    if (!run.target().classOwned(handler)) continue;
                    logger.removeHandler(handler);
                    removed++;
                }
            }
            run.count(MessageKey.CLEAN_LOG_HANDLERS, removed);
        });
    }

    private interface Body {
        void run(CleanRun run) throws Exception;
    }

    private static CleanStep step(String name, Body body) {
        return new CleanStep() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void run(CleanRun run) throws Exception {
                body.run(run);
            }
        };
    }
}
