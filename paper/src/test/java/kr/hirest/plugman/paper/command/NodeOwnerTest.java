package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.PaperBrigadier;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class NodeOwnerTest {
    private final Sim sim = new Sim();
    private final NodeOwner owner = new NodeOwner(sim);

    private NodeOwner.Info info(String label, CommandTarget target) {
        return owner.classify(sim.at(label), target);
    }

    private Set<String> owned(CommandTarget target) {
        var out = new TreeSet<String>();
        for (var child : sim.nms.getRoot().getChildren()) if (owner.classify(child, target).target()) out.add(child.getName());
        return out;
    }

    @Test
    void aBukkitCommandOwnsItsLabelAliasesAndNamespacedTwins() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.bukkit("foo", "f");
        assertEquals(Set.of("a:foo", "foo", "a:f", "f"), owned(a));
        assertEquals(Set.of(), owned(b));
        var other = info("foo", b);
        assertEquals(NodeOwner.Kind.BUKKIT, other.kind());
        assertEquals(NodeOwner.Relation.OTHER, other.relation());
        assertSame(a.plugin, other.owner());
    }

    @Test
    void aBrigadierApiCommandOwnsItsAliasSetByMetaIdentity() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.api("bar", "br");
        assertEquals(Set.of("a:bar", "bar", "a:br", "br"), owned(a));
        var other = info("br", b);
        assertEquals(NodeOwner.Kind.API, other.kind());
        assertEquals(NodeOwner.Relation.OTHER, other.relation());
        assertSame(a.plugin, other.owner());
        assertSame(a.meta, other.meta());
    }

    @Test
    void anApiNodeOfAStaleMetaWithTheTargetsNameIsTheTargets() throws Exception {
        var a = sim.plugin("A");
        var stale = new org.bukkit.plugin.PluginDescriptionFile("a", "0.9", "x.Main");
        var literal = LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal("old").executes(c -> 1).build();
        sim.paperCommands.registerWithFlagsInternal(stale, "a", null, literal, "d", List.of(), Set.of());
        assertEquals(NodeOwner.Relation.TARGET, info("old", a).relation());
        var b = sim.plugin("B");
        assertEquals(NodeOwner.Relation.NONE, info("old", b).relation());
        assertEquals(NodeOwner.Kind.VANILLA, info("old", b).kind());
    }

    @Test
    void aMetaThatAnotherLoadedPluginHasIsNeverTakenByName() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        b.api("bar");
        assertEquals(NodeOwner.Relation.OTHER, info("bar", a).relation());
        assertEquals(NodeOwner.Relation.TARGET, info("bar", b).relation());
    }

    @Test
    void aRawNodeBelongsToTheLoaderThatDefinedItsCode() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.raw("baz");
        assertEquals(Set.of("a:baz", "baz"), owned(a));
        var other = info("baz", b);
        assertEquals(NodeOwner.Kind.RAW, other.kind());
        assertEquals(NodeOwner.Relation.OTHER, other.relation());
        assertSame(a.plugin, other.owner());
    }

    @Test
    void aMixedTreeIsNotOwnedAndItsOwnChildIsFound() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        b.raw("shared");
        a.mergeChild("shared", "extra");
        var forA = info("shared", a);
        assertEquals(NodeOwner.Relation.MIXED, forA.relation());
        assertSame(b.plugin, forA.owner());
        // N3 of the re-check: a root that only B can have made is B's; what A merged below it is kept by the cleaner
        assertEquals(NodeOwner.Relation.TARGET, info("shared", b).relation());
    }

    @Test
    void aTreeWhoseExecutableDescendantsAreAllTheTargetsIsTheTargets() {
        var a = sim.plugin("A");
        a.mergeChild("serverroot", "only");
        assertEquals(NodeOwner.Relation.TARGET, info("serverroot", a).relation());
    }

    @Test
    void aVanillaNodeBelongsToNobody() {
        var a = sim.plugin("A");
        sim.vanilla("tp");
        var result = info("tp", a);
        assertEquals(NodeOwner.Kind.VANILLA, result.kind());
        assertEquals(NodeOwner.Relation.NONE, result.relation());
        assertEquals(NodeOwner.Kind.VANILLA, info("minecraft:tp", a).kind());
    }

    @Test
    void aServerInternalBrigadierCommandIsInternal() {
        var a = sim.plugin("A");
        sim.internalApi("paper");
        assertEquals(NodeOwner.Kind.INTERNAL, info("paper", a).kind());
        assertEquals(NodeOwner.Relation.NONE, info("paper:paper", a).relation());
    }

    @Test
    void aCommandsYmlAliasIsNobodysAndKeepsItsKind() {
        var a = sim.plugin("A");
        a.bukkit("foo");
        sim.alias("fa", "foo");
        assertEquals(NodeOwner.Kind.ALIAS, info("fa", a).kind());
        assertEquals(NodeOwner.Relation.NONE, info("fa", a).relation());
    }

    @Test
    void aCodeLessRedirectToTheTargetsNodeIsTheTargetsAndOtherRedirectsAreNobodys() {
        var a = sim.plugin("A");
        a.raw("real");
        sim.vanilla("tp");
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("toreal").redirect(sim.at("real")).build());
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("totp").redirect(sim.at("tp")).build());
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("toroot").redirect(sim.nms.getRoot()).build());
        sim.nms.getRoot().addChild(PaperBrigadier.copyLiteral("copy", (LiteralCommandNode<CommandSourceStack>) sim.at("real")));
        assertEquals(NodeOwner.Relation.TARGET, info("toreal", a).relation());
        assertEquals(NodeOwner.Relation.NONE, info("totp", a).relation());
        assertEquals(NodeOwner.Relation.NONE, info("toroot", a).relation());
        assertEquals(NodeOwner.Relation.TARGET, info("copy", a).relation());
    }

    @Test
    void aChainOfRedirectsToNothingOwnsNothing() {
        var a = sim.plugin("A");
        var first = LiteralArgumentBuilder.<CommandSourceStack>literal("c1").build();
        var second = LiteralArgumentBuilder.<CommandSourceStack>literal("c2").redirect(first).build();
        sim.nms.getRoot().addChild(second);
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("c3").redirect(second).build());
        assertEquals(NodeOwner.Relation.NONE, info("c3", a).relation());
    }

    @Test
    void aCopyOfABukkitNodeWithoutWrapperIsRecognisedByItsBrigadierCommand() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.bukkit("foo");
        var copy = PaperBrigadier.copyLiteral("zz", (LiteralCommandNode<CommandSourceStack>) sim.at("foo"));
        sim.nms.getRoot().addChild(copy);
        assertEquals(null, copy.wrappedCached);
        assertNotNull(owner.bukkitCommand(copy));
        assertEquals(NodeOwner.Relation.TARGET, info("zz", a).relation());
        assertEquals(NodeOwner.Relation.OTHER, info("zz", b).relation());
    }

    @Test
    void aBukkitCommandOfADeadPluginHasNoOwner() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        b.bukkit("gone");
        sim.unlist(b);
        assertEquals(NodeOwner.Relation.NONE, info("gone", a).relation());
        assertEquals(NodeOwner.Kind.INTERNAL, info("gone", a).kind());
    }

    @Test
    void aClassOwnedBukkitCommandThatNamesNoPluginIsTheTargets() {
        var a = sim.plugin("A");
        sim.map.put("plainlabel", a.plain("plainlabel"));
        assertEquals(NodeOwner.Relation.TARGET, info("plainlabel", a).relation());
    }

    /** A subtree is only walked when its summary says that something in it may be the target's. */
    @Test
    void theSummaryOfASubtreeSeesEveryKindOfCode() {
        java.util.function.Predicate<CommandSourceStack> requirement = source -> sim != null;
        com.mojang.brigadier.RedirectModifier<CommandSourceStack> modifier = context -> sim == null ? null : List.of(context.getSource());
        com.mojang.brigadier.Command<CommandSourceStack> command = context -> sim == null ? 0 : 1;
        com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> suggestions = (context, builder) -> sim == null ? null : builder.buildFuture();
        var type = com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 7);
        var target = LiteralArgumentBuilder.<CommandSourceStack>literal("to").build();
        var kinds = new java.util.LinkedHashMap<Object, com.mojang.brigadier.builder.ArgumentBuilder<CommandSourceStack, ?>>();
        kinds.put(requirement, LiteralArgumentBuilder.<CommandSourceStack>literal("x").requires(requirement));
        kinds.put(modifier, LiteralArgumentBuilder.<CommandSourceStack>literal("x").fork(target, modifier));
        kinds.put(command, LiteralArgumentBuilder.<CommandSourceStack>literal("x").executes(command));
        kinds.put(suggestions, com.mojang.brigadier.builder.RequiredArgumentBuilder.<CommandSourceStack, Integer>argument("x", type).suggests(suggestions));
        kinds.put(type, com.mojang.brigadier.builder.RequiredArgumentBuilder.<CommandSourceStack, Integer>argument("x", type));
        var nobody = NodeOwner.nobody();
        kinds.forEach((code, builder) -> {
            for (var deep : List.of(false, true)) {
                var child = deep ? LiteralArgumentBuilder.<CommandSourceStack>literal("between").then(builder) : builder;
                var root = LiteralArgumentBuilder.<CommandSourceStack>literal("root").then(child).build();
                var owner = new CommandTarget() {
                    @Override
                    public io.papermc.paper.plugin.configuration.PluginMeta meta() {
                        return nobody.meta();
                    }

                    @Override
                    public org.bukkit.plugin.Plugin plugin() {
                        return null;
                    }

                    @Override
                    public boolean classOwned(Object o) {
                        return o == code;
                    }

                    @Override
                    public boolean owns(org.bukkit.plugin.Plugin p) {
                        return false;
                    }
                };
                var summary = new NodeOwner(sim).pass(owner).summary(root);
                assertEquals(true, summary.anyOwned(), code.toString());
                assertEquals(code == command, summary.anyExec() && summary.allExecOwned(), code.toString());
                assertEquals(code == modifier, summary.anyRedirect());
                assertEquals(false, new NodeOwner(sim).pass(nobody).summary(root).anyOwned());
            }
        });
    }
}
