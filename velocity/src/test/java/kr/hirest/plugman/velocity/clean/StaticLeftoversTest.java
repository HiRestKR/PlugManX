package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.permission.PermissionFunction;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Click callbacks, translators, handler adapters and boss bar listeners in the places the proxy keeps them. */
class StaticLeftoversTest extends CleanerTest {
    private FakePlayers fake;
    private StaticLeftovers statics;

    @BeforeEach
    void statics() throws Exception {
        fake = new FakePlayers();
        statics = new StaticLeftovers(world.internals, world.events, world.server);
    }

    @AfterEach
    void endPlayers() {
        fake.close();
    }

    private static void registerClick(Object callback) throws Exception {
        var type = ProxyJar.type("adventure.ClickCallbackManager");
        type.getMethod("register", ClickCallback.class, ClickCallback.Options.class)
            .invoke(type.getField("INSTANCE").get(null), callback, ClickCallback.Options.builder().build());
    }

    @Test
    void aCallbackWrappedByAdventuresOwnCombinatorsIsFound() throws Exception {
        var target = world.load("target");
        registerClick(world.call(target, "clickFiltered"));
        var mine = target.instance().getClass().getClassLoader();

        assertEquals(1, statics.remaining(mine));
        assertEquals(1, statics.clean(target(target), ProxyWorld.log()).clickCallbacks());
        assertEquals(0, statics.remaining(mine));
    }

    @Test
    void aCallbackOfAnotherPluginThatCapturedAnObjectOfTheTargetStays() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        registerClick(world.call(other, "clickHolding", target.instance()));
        var mine = target.instance().getClass().getClassLoader();
        var theirs = other.instance().getClass().getClassLoader();
        try {
            assertEquals(0, statics.remaining(mine), "the callback is the other plugin's, whatever it holds");
            assertEquals(0, statics.clean(target(target), ProxyWorld.log()).clickCallbacks());
            assertEquals(1, statics.remaining(theirs));
        } finally {
            statics.clean(theirs, ProxyWorld.log());
        }
    }

    @Test
    void aTranslationStoreOfTheSameNamespaceIsReportedBecauseItCannotBeAttributed() throws Exception {
        var target = world.load("target");
        var store = net.kyori.adventure.translation.TranslationStore.messageFormat(net.kyori.adventure.key.Key.key("target", "store"));
        net.kyori.adventure.translation.GlobalTranslator.translator().addSource(store);
        try {
            var log = ProxyWorld.log();

            statics.clean(target(target), log);

            assertEquals(List.of("residue.remaining[CLEAN_TRANSLATORS, 1, target]"), log.residues());
        } finally {
            net.kyori.adventure.translation.GlobalTranslator.translator().removeSource(store);
        }
    }

    @Test
    void oneBossBarThatManyPlayersSeeIsOneBar() throws Exception {
        var target = world.load("target");
        var bar = BossBar.bossBar(Component.text("bar"), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        bar.addListener((BossBar.Listener) world.call(target, "barListener"));
        var view = ProxyJar.type("adventure.VelocityBossBarImplementation").getMethod("get", BossBar.class).invoke(null, bar);
        for (var i = 0; i < 3; i++) {
            var player = fake.player(PermissionFunction.ALWAYS_TRUE);
            world.players.add(player);
            FakePlayers.bossBars(player).add(view);
        }
        var mine = target.instance().getClass().getClassLoader();

        assertEquals(1, statics.remaining(mine));
        assertEquals(new StaticLeftovers.Result(0, 0, 0, 1, 0), statics.clean(target(target), ProxyWorld.log()));
    }

    @Test
    void whatTheTargetLeftInStaticPlacesGoesAndWhatOthersLeftStays() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        registerClick(world.call(target, "click"));
        registerClick(world.call(other, "click"));
        world.call(target, "translator");
        world.call(other, "translator");
        world.call(target, "adapter");
        world.call(other, "adapter");
        var player = fake.player(PermissionFunction.ALWAYS_TRUE);
        world.players.add(player);
        var bar = BossBar.bossBar(Component.text("bar"), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        bar.addListener((BossBar.Listener) world.call(target, "barListener"));
        bar.addListener((BossBar.Listener) world.call(other, "barListener"));
        FakePlayers.bossBars(player).add(ProxyJar.type("adventure.VelocityBossBarImplementation").getMethod("get", BossBar.class).invoke(null, bar));
        var mine = target.instance().getClass().getClassLoader();
        var theirs = other.instance().getClass().getClassLoader();
        try {
            assertEquals(4, statics.remaining(mine));
            var log = ProxyWorld.log();

            assertEquals(new StaticLeftovers.Result(1, 1, 1, 1, 0), statics.clean(target(target), log));

            assertEquals(0, statics.remaining(mine));
            assertEquals(4, statics.remaining(theirs));
            assertEquals(List.of(new CleanCount("click-callbacks", 1), new CleanCount("translators", 1), new CleanCount("handler-adapters", 1),
                new CleanCount("boss-bar-listeners", 1)), log.counts());
            assertEquals(new StaticLeftovers.Result(0, 0, 0, 0, 1), statics.clean(target(target), log), "the bar is left with listeners nobody can be blamed for");
            assertEquals(List.of(), log.residues());
        } finally {
            statics.clean(theirs, ProxyWorld.log());
        }
    }
}
