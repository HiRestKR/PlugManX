package kr.hirest.plugman.paper.clean;

import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import io.papermc.paper.adventure.providers.ClickCallbackProviderImpl;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.Marker;
import kr.hirest.plugman.paper.testkit.OwnedClick;
import kr.hirest.plugman.paper.testkit.OwnedGentle;
import kr.hirest.plugman.paper.testkit.OwnedHandler;
import kr.hirest.plugman.paper.testkit.OwnedInit;
import kr.hirest.plugman.paper.testkit.OwnedRenderer;
import kr.hirest.plugman.paper.testkit.OwnedSerializable;
import kr.hirest.plugman.paper.testkit.OwnedTranslator;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The JVM-wide tables, with the real static registries of the server and of Adventure. */
class StaticRegistriesTest {
    private static final Internals INTERNALS = Internals.resolve();

    private static TargetRef ref(ClassLoader own) {
        return new TargetRef(FakePlugins.meta("Target"), null, List.of(own));
    }

    @Test
    void channelInitializersOfTheTargetAreRemoved() {
        var own = new IsolatedLoader(OwnedInit.class);
        var mine = Key.key("tptest", "mine");
        var foreign = Key.key("tptest", "foreign");
        ChannelInitializeListenerHolder.addListener(mine, (io.papermc.paper.network.ChannelInitializeListener) own.instance(OwnedInit.class));
        ChannelInitializeListenerHolder.addListener(foreign, new OwnedInit());
        try {
            var report = new Cleaner(List.of(StaticRegistryCleaner.channelInitializers()), reason -> "").run(ref(own));
            assertEquals(List.of(new CleanCount("channel-initializers", 1)), report.counts());
            assertFalse(ChannelInitializeListenerHolder.hasListener(mine));
            assertTrue(ChannelInitializeListenerHolder.hasListener(foreign));
        } finally {
            ChannelInitializeListenerHolder.removeListener(mine);
            ChannelInitializeListenerHolder.removeListener(foreign);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void serializationAliasesOfClassesOfTheTargetAreRemoved() throws ClassNotFoundException {
        var own = new IsolatedLoader(OwnedSerializable.class);
        var mine = (Class<? extends ConfigurationSerializable>) own.loadClass(OwnedSerializable.class.getName());
        ConfigurationSerialization.registerClass(mine, "tptest-mine");
        ConfigurationSerialization.registerClass(OwnedSerializable.class, "tptest-foreign");
        try {
            var report = new Cleaner(List.of(StaticRegistryCleaner.serialization(INTERNALS.misc())), reason -> "").run(ref(own));
            assertTrue(report.counts().stream().anyMatch(count -> count.what().equals("serialization") && count.count() >= 1), report.counts().toString());
            assertFalse(INTERNALS.misc().serializationAliases().containsKey("tptest-mine"));
            assertTrue(INTERNALS.misc().serializationAliases().containsKey("tptest-foreign"));
        } finally {
            INTERNALS.misc().serializationAliases().remove("tptest-mine");
            INTERNALS.misc().serializationAliases().remove("tptest-foreign");
        }
    }

    @Test
    void translatorSourcesOfTheTargetByClassOrNamespaceAreRemoved() {
        var own = new IsolatedLoader(OwnedTranslator.class);
        var byNamespace = new kr.hirest.plugman.paper.testkit.NamedTranslator(Key.key("target", "lang"));
        var byClass = (net.kyori.adventure.translation.Translator) own.instance(OwnedTranslator.class);
        var foreign = new kr.hirest.plugman.paper.testkit.NamedTranslator(Key.key("elsewhere", "lang"));
        GlobalTranslator.translator().addSource(byNamespace);
        GlobalTranslator.translator().addSource(byClass);
        GlobalTranslator.translator().addSource(foreign);
        try {
            var report = new Cleaner(List.of(StaticRegistryCleaner.translators()), reason -> "").run(ref(own));
            assertEquals(List.of(new CleanCount("translators", 2)), report.counts());
            var left = new ArrayList<Object>();
            GlobalTranslator.translator().sources().forEach(left::add);
            assertTrue(left.contains(foreign));
            assertFalse(left.contains(byNamespace) || left.contains(byClass));
        } finally {
            GlobalTranslator.translator().removeSource(foreign);
            GlobalTranslator.translator().removeSource(byNamespace);
            GlobalTranslator.translator().removeSource(byClass);
        }
    }

    @Test
    void logHandlersOfTheTargetAreRemovedFromAnyLogger() {
        var own = new IsolatedLoader(OwnedHandler.class);
        var logger = Logger.getLogger("kr.hirest.plugman.test.handlers");
        var foreign = new OwnedHandler();
        logger.addHandler((java.util.logging.Handler) own.instance(OwnedHandler.class));
        logger.addHandler(foreign);
        try {
            var report = new Cleaner(List.of(StaticRegistryCleaner.logHandlers()), reason -> "").run(ref(own));
            assertEquals(List.of(new CleanCount("log-handlers", 1)), report.counts());
            assertEquals(List.of(foreign), List.of(logger.getHandlers()));
        } finally {
            logger.removeHandler(foreign);
        }
    }

    @Test
    void mapRenderersOfTheTargetLeaveTheView() {
        var own = new IsolatedLoader(OwnedRenderer.class);
        var renderers = new ArrayList<MapRenderer>();
        var mine = (MapRenderer) own.instance(OwnedRenderer.class);
        var foreign = new OwnedRenderer();
        renderers.add(mine);
        renderers.add(foreign);
        var view = (MapView) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{MapView.class}, (p, m, a) -> switch (m.getName()) {
            case "getRenderers" -> new ArrayList<>(renderers);
            case "removeRenderer" -> renderers.remove(a[0]);
            default -> throw new UnsupportedOperationException(m.getName());
        });
        var report = new Cleaner(List.of(new MapCleaner(() -> List.of(view))), reason -> "").run(ref(own));
        assertEquals(List.of(new CleanCount("map-renderers", 1)), report.counts());
        assertEquals(List.of(foreign), renderers);
    }

    @Test
    void clickAndPackCallbacksOfTheTargetAreRemovedFromTablesAndQueues() {
        var own = new IsolatedLoader(OwnedClick.class, Marker.class);
        var manager = ClickCallbackProviderImpl.ADVENTURE_CLICK_MANAGER;
        var options = ClickCallback.Options.builder().build();
        manager.addCallback((ClickCallback<Audience>) own.instance(OwnedClick.class), options);
        manager.handleQueue(1);
        manager.addCallback((ClickCallback<Audience>) own.instance(OwnedClick.class), options);
        manager.addCallback(new OwnedClick(), options);
        manager.handleQueue(1);
        manager.addCallback((ClickCallback<Audience>) own.instance(OwnedClick.class), options);
        var packs = new HashMap<UUID, Object>();
        packs.put(UUID.randomUUID(), own.instance(Marker.class));
        packs.put(UUID.randomUUID(), new Marker());
        try {
            var report = new Cleaner(List.of(new CallbackCleaner(INTERNALS.misc(), () -> List.of(packs))), reason -> "").run(ref(own));
            assertEquals(List.of(new CleanCount("click-callbacks", 3), new CleanCount("pack-callbacks", 1)), report.counts());
            assertEquals(1, packs.size());
            assertEquals(1, INTERNALS.misc().clickCallbacks(manager).size());
            assertEquals(0, INTERNALS.misc().clickQueue(manager).size());
        } finally {
            INTERNALS.misc().clickCallbacks(manager).values().removeIf(stored -> true);
            INTERNALS.misc().clickQueue(manager).clear();
        }
    }

    @Test
    void gentleUnloadEntriesOfThePluginOrOfClassesOfTheTargetAreRemoved() {
        var own = new IsolatedLoader(OwnedGentle.class);
        var target = FakePlugins.plugin("TpGentleTarget");
        var viaClass = FakePlugins.plugin("TpGentleOther");
        var bystander = FakePlugins.plugin("TpGentleBystander");
        assertTrue(PlugManAPI.pleaseAddMeToGentleUnload(target, new OwnedGentle()));
        assertTrue(PlugManAPI.pleaseAddMeToGentleUnload(viaClass, (bukkit.com.rylinaux.plugman.api.GentleUnload) own.instance(OwnedGentle.class)));
        assertTrue(PlugManAPI.pleaseAddMeToGentleUnload(bystander, new OwnedGentle()));
        var ref = new TargetRef(target.getPluginMeta(), target, List.of(own));
        try {
            var report = new Cleaner(List.of(new GentleUnloads()), reason -> "").run(ref);
            assertEquals(List.of(new CleanCount("gentle-unloads", 2)), report.counts());
            var left = PlugManAPI.getGentleUnloads();
            assertTrue(left.containsKey(bystander));
            assertFalse(left.containsKey(target) || left.containsKey(viaClass));
        } finally {
            var cleanup = new TargetRef(bystander.getPluginMeta(), bystander, List.of());
            new Cleaner(List.of(new GentleUnloads()), reason -> "").run(cleanup);
        }
    }
}
