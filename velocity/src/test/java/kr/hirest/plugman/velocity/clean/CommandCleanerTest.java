package kr.hirest.plugman.velocity.clean;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Commands on the real {@code VelocityCommandManager}. */
class CommandCleanerTest extends CleanerTest {
    private CommandCleaner cleaner;

    @BeforeEach
    void cleaner() {
        cleaner = new CommandCleaner(world.internals, world.commands, new CommandOwner(world.internals));
    }

    private CommandCleaner.Result clean(ProxyWorld.Loaded plugin, CleanLog log) {
        return cleaner.clean(target(plugin), log);
    }

    @Test
    void theLaterRegistrantKeepsTheSharedAliasesWhenTheEarlierOneIsCleanedFirst() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "simple", true, "alpha", "beta");
        world.call(b, "simple", true, "alpha", "beta");
        assertSame(b.instance(), world.commands.getCommandMeta("alpha").getPlugin());

        var log = ProxyWorld.log();
        var first = clean(a, log);

        assertEquals(new CommandCleaner.Result(0, 0), first);
        assertEquals(List.of(), log.counts());
        assertSame(b.instance(), world.commands.getCommandMeta("beta").getPlugin());
        assertTrue(world.execute("alpha"));
        assertEquals(1, world.number(b, "commandRuns"));
        assertEquals(0, world.number(a, "commandRuns"));

        var second = ProxyWorld.log();
        assertEquals(new CommandCleaner.Result(2, 0), clean(b, second));
        assertEquals(List.of(new CleanCount("commands", 2)), second.counts());
        assertFalse(world.commands.hasCommand("alpha"));
        assertFalse(world.commands.hasCommand("beta"));
    }

    @Test
    void theLaterRegistrantCanBeCleanedFirstAndTheEarlierOneHasNothingLeft() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(b, "simple", true, "alpha", "beta");
        world.call(a, "simple", true, "alpha", "beta");

        assertEquals(new CommandCleaner.Result(2, 0), clean(a, ProxyWorld.log()));
        assertFalse(world.commands.hasCommand("alpha"));
        assertEquals(new CommandCleaner.Result(0, 0), clean(b, ProxyWorld.log()));
    }

    @Test
    void aBrigadierCommandIsOwnedByItsRegistrantAndKeepsTheOthers() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "brigadier", true, "walpha");
        world.call(b, "brigadier", true, "wbeta");

        assertEquals(new CommandCleaner.Result(1, 0), clean(a, ProxyWorld.log()));
        assertFalse(world.commands.hasCommand("walpha"));
        assertTrue(world.commands.hasCommand("wbeta"));
        assertTrue(world.execute("wbeta"));
    }

    @Test
    void aBrigadierCommandWithoutPluginIsOwnedByItsClassLoader() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "brigadier", false, "anon");
        world.call(b, "brigadier", false, "other");
        assertNull(world.commands.getCommandMeta("anon").getPlugin());

        assertEquals(new CommandCleaner.Result(1, 0), clean(a, ProxyWorld.log()));
        assertFalse(world.commands.hasCommand("anon"));
        assertTrue(world.commands.hasCommand("other"));
        assertEquals(1, cleaner.remaining(target(b)));
    }

    @Test
    void aSimpleCommandWithoutPluginIsFoundThroughTheValuesTheProxyCaptured() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "simple", false, "anons", "anons2");
        world.call(b, "simple", false, "others");
        assertNull(world.commands.getCommandMeta("anons").getPlugin());

        assertEquals(new CommandCleaner.Result(2, 0), clean(a, ProxyWorld.log()));
        assertFalse(world.commands.hasCommand("anons"));
        assertFalse(world.commands.hasCommand("anons2"));
        assertTrue(world.commands.hasCommand("others"));
    }

    @Test
    void aRootNodeThatNoAliasRefersToIsRemovedOnlyWhenTheTargetMadeIt() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        var root = world.internals.commands().dispatcher(world.commands).getRoot();
        root.addChild(cast(world.call(a, "orphan", "ghost")));
        root.addChild(cast(world.call(b, "orphan", "ghost2")));
        assertNull(world.commands.getCommandMeta("ghost"));

        var log = ProxyWorld.log();
        assertEquals(new CommandCleaner.Result(0, 1), clean(a, log));
        assertEquals(List.of(new CleanCount("command-children", 1)), log.counts());
        assertNull(root.getChild("ghost"));
        assertNotNull(root.getChild("ghost2"));
    }

    @Test
    void anAliasThatAnotherPluginRegisteredInTheGapIsNotRemoved() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "simple", true, "gap");
        var owner = new CommandOwner(world.internals) {
            private boolean gap = true;

            @Override
            public Ownership ownership(CleanTarget target, CommandMeta meta, CommandNode<CommandSource> node) {
                var owned = super.ownership(target, meta, node);
                if (owned == Ownership.TARGET && gap) {
                    gap = false;
                    try {
                        world.call(b, "simple", true, "gap");
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                return owned;
            }
        };

        var result = new CommandCleaner(world.internals, world.commands, owner).clean(target(a), ProxyWorld.log());

        assertEquals(0, result.aliases());
        assertSame(b.instance(), world.commands.getCommandMeta("gap").getPlugin());
        assertTrue(world.execute("gap"));
        assertEquals(1, world.number(b, "commandRuns"));
    }

    @Test
    void aSecondPassFindsNothingAndTheCountIsHonest() throws Exception {
        var a = world.load("pa");
        world.call(a, "simple", true, "one", "two");
        world.call(a, "brigadier", false, "three");
        assertEquals(3, cleaner.remaining(target(a)));

        var log = ProxyWorld.log();
        assertEquals(new CommandCleaner.Result(3, 0), clean(a, log));
        assertEquals(0, cleaner.remaining(target(a)));
        assertEquals(new CommandCleaner.Result(0, 0), clean(a, log));
        assertEquals(List.of(new CleanCount("commands", 3)), log.counts());
        assertEquals(List.of(), log.residues());
    }

    @Test
    void aProxyLambdaWhoseCapturedValuesCannotBeReadIsNeverRemovedAndIsReportedOnce() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "simple", false, "mystery");
        world.call(b, "simple", false, "other");
        var unreadable = new CommandOwner(world.internals, values -> java.util.Optional.empty());
        var careful = new CommandCleaner(world.internals, world.commands, unreadable);
        var log = ProxyWorld.log();

        var result = careful.clean(target(a), log);

        assertEquals(new CommandCleaner.Result(0, 0, 2), result);
        assertTrue(world.commands.hasCommand("mystery"));
        assertTrue(world.commands.hasCommand("other"));
        assertEquals(1, log.residues().size());
        assertTrue(log.residues().getFirst().startsWith("residue.remaining[CLEAN_COMMANDS, 2, "), log.residues().toString());
        assertTrue(log.residues().getFirst().contains("mystery") && log.residues().getFirst().contains("other"), log.residues().toString());
    }

    @Test
    void aNodeThatAnotherPluginAlreadyPutInKeepsItsCommandWhileOnlyTheTargetsMetaGoes() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "simple", true, "half");
        var targetsMeta = world.commands.getCommandMeta("half");
        var metas = world.internals.commands().commandMetas(world.commands);
        var owner = new CommandOwner(world.internals) {
            private boolean once = true;

            @Override
            public Ownership ownership(CleanTarget target, CommandMeta meta, CommandNode<CommandSource> node) {
                var owned = super.ownership(target, meta, node);
                if (owned == Ownership.TARGET && once) {
                    once = false;
                    try {
                        world.call(b, "simple", true, "half");
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    metas.put("half", targetsMeta);
                }
                return owned;
            }
        };

        new CommandCleaner(world.internals, world.commands, owner).clean(target(a), ProxyWorld.log());

        assertTrue(world.commands.hasCommand("half"), "the node of the other plugin stays");
        assertNull(world.commands.getCommandMeta("half"), "the target's meta is gone");
        assertTrue(world.execute("half"));
        assertEquals(1, world.number(b, "commandRuns"));
    }


    @Test
    void aNodeThatAnotherPluginPutInWithoutAPluginMetaKeepsItsCommandWhileOnlyTheTargetsMetaGoes() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "simple", true, "half");
        var targetsMeta = world.commands.getCommandMeta("half");
        var metas = world.internals.commands().commandMetas(world.commands);
        var owner = new CommandOwner(world.internals) {
            private boolean once = true;

            @Override
            public Ownership ownership(CleanTarget target, CommandMeta meta, CommandNode<CommandSource> node) {
                var owned = super.ownership(target, meta, node);
                if (owned == Ownership.TARGET && once) {
                    once = false;
                    try {
                        world.call(b, "simple", false, "half");
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    metas.put("half", targetsMeta);
                }
                return owned;
            }
        };

        new CommandCleaner(world.internals, world.commands, owner).clean(target(a), ProxyWorld.log());

        assertTrue(world.commands.hasCommand("half"), "the node of the other plugin stays");
        assertNull(world.commands.getCommandMeta("half"), "the target's meta is gone");
        assertTrue(world.execute("half"));
        assertEquals(1, world.number(b, "commandRuns"));
    }

    @Test
    void aCommandOfAnotherPluginThatHoldsAnObjectOfTheTargetIsNotTheTargets() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        var root = world.internals.commands().dispatcher(world.commands).getRoot();
        root.addChild(cast(world.call(b, "tree", "holder", cast(world.call(a, "orphan", "inside")))));

        var log = ProxyWorld.log();
        var result = cleaner.clean(target(a), log);

        assertEquals(new CommandCleaner.Result(0, 0, 1), result, "kept, but reported: it holds the target's loader");
        assertTrue(log.residues().getFirst().startsWith("residue.remaining[CLEAN_COMMANDS, 1, holder"), log.residues().toString());
        assertNotNull(root.getChild("holder"));
        assertEquals(0, cleaner.remaining(target(a)), "the holder is the other plugin's, whatever hangs below it");
    }

    @Test
    void aTreeWithNodesOfTwoPluginsIsNeverRemovedAndIsReported() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        var root = world.internals.commands().dispatcher(world.commands).getRoot();
        root.addChild(LiteralArgumentBuilder.<CommandSource>literal("mixed").then(cast(world.call(a, "orphan", "ma")))
            .then(cast(world.call(b, "orphan", "mb"))).build());
        var log = ProxyWorld.log();

        var result = cleaner.clean(target(a), log);

        assertEquals(new CommandCleaner.Result(0, 0, 1), result);
        assertNotNull(root.getChild("mixed"));
        assertTrue(log.residues().getFirst().startsWith("residue.remaining[CLEAN_COMMANDS, 1, mixed"), log.residues().toString());
    }

    @Test
    void aCommandOfTheTargetWhoseTreeHasABareNodeOfAnotherPluginIsStillUnregistered() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "brigadierWith", "lib", world.call(b, "bareChild", "sub"));
        assertTrue(world.commands.hasCommand("lib"));

        var result = clean(a, ProxyWorld.log());

        assertEquals(1, result.aliases());
        assertFalse(world.commands.hasCommand("lib"), "the meta names the target and the root's wrapper too, whatever hangs below");
        assertNull(world.commands.getCommandMeta("lib"));
    }

    @Test
    void aRedirectRootOfTheTargetIsUnregistered() throws Exception {
        var a = world.load("pa");
        world.call(a, "redirectTo", "redir", world.call(a, "orphan", "base"));
        assertTrue(world.commands.hasCommand("redir"));

        assertEquals(1, clean(a, ProxyWorld.log()).aliases());

        assertFalse(world.commands.hasCommand("redir"), "a root without a command of its own is still the target's when the meta says so");
    }

    @Test
    void aRootOfTheTargetWhoseRequirementComesFromALibraryPluginIsUnregistered() throws Exception {
        var a = world.load("pa");
        var library = world.load("lib");
        world.call(a, "brigadierGate", "gate", world.call(library, "predicate"));
        assertTrue(world.commands.hasCommand("gate"));

        assertEquals(1, clean(a, ProxyWorld.log()).aliases());

        assertFalse(world.commands.hasCommand("gate"), "every subcommand names the target; the requirement proves nothing");
    }

    @Test
    void aRootOfTheTargetWithAWrappedAndABareChildOfTwoPluginsIsUnregistered() throws Exception {
        var a = world.load("pa");
        var b = world.load("pb");
        world.call(a, "brigadierMixed", "mix", world.call(b, "bareChild", "sub"));
        assertTrue(world.commands.hasCommand("mix"));

        assertEquals(1, clean(a, ProxyWorld.log()).aliases());

        assertFalse(world.commands.hasCommand("mix"));
    }

    @SuppressWarnings("unchecked")
    private static CommandNode<CommandSource> cast(Object node) {
        return (CommandNode<CommandSource>) node;
    }
}
