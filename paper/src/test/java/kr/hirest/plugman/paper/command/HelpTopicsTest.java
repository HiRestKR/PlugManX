package kr.hirest.plugman.paper.command;

import kr.hirest.plugman.paper.check.Internals;
import org.bukkit.command.Command;
import org.bukkit.craftbukkit.help.CommandAliasHelpTopic;
import org.bukkit.help.GenericCommandHelpTopic;
import org.bukkit.help.HelpMap;
import org.bukkit.help.HelpTopic;
import org.bukkit.help.HelpTopicFactory;
import org.bukkit.help.IndexHelpTopic;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HelpTopicsTest {
    private final Sim sim = new Sim();

    /** A plain map for topics and factories, the real command map for lookups, the real private-field handles. */
    @SuppressWarnings("rawtypes")
    private final class FakeHelp implements HelpSurface {
        final Map<String, HelpTopic> topics = new TreeMap<>();
        final Map<Class, HelpTopicFactory<Command>> factories = new HashMap<>();

        @Override
        public Map<String, HelpTopic> topics() {
            return topics;
        }

        @Override
        public Map<Class, HelpTopicFactory<Command>> factories() {
            return factories;
        }

        @Override
        public Command commandOf(HelpTopic generic) {
            return Internals.resolve().commands().commandOf(generic);
        }

        @Override
        public Collection<HelpTopic> topicsOf(HelpTopic index) {
            return Internals.resolve().commands().topicsOf(index);
        }

        final java.util.Set<String> ignored = new java.util.HashSet<>();
        final java.util.List<String> amended = new ArrayList<>();
        final Map<String, Command> override = new HashMap<>();
        final Map<String, java.util.function.Supplier<Command>> wrappers = new HashMap<>();

        @Override
        public java.util.Set<String> ignoredPlugins() {
            return ignored;
        }

        @Override
        public void amend(Collection<HelpTopic> topics) {
            for (var topic : topics) amended.add(topic.getName());
        }

        @Override
        public Object lock() {
            return this;
        }

        @Override
        public Command command(String label) {
            if (wrappers.containsKey(label)) return wrappers.get(label).get();
            return override.containsKey(label) ? override.get(label) : sim.commandMap.getCommand(label);
        }

        @Override
        public HelpMap map() {
            return null;
        }

        @Override
        public void add(HelpTopic topic) {
            topics.putIfAbsent(topic.getName(), topic);
        }
    }

    private final FakeHelp help = new FakeHelp();
    private final HelpTopics helpTopics = new HelpTopics(help);
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);

    /** What the server's command map answers for a Brigadier label: a new wrapper object on every call. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void wrapped(String label, Sim.Sp plugin) {
        help.wrappers.put(label, () -> new io.papermc.paper.command.brigadier.PluginVanillaCommandWrapper(label, "d", "/" + label,
            List.of(), (com.mojang.brigadier.tree.CommandNode) sim.at(label), plugin.plugin));
    }

    @Test
    void aBrigadierCommandGetsItsTopicsAlthoughEveryLookupMakesANewWrapper() {
        var t = sim.plugin("T");
        t.api("heal");
        wrapped("heal", t);
        wrapped("t:heal", t);

        int added = helpTopics.add(t, List.of("heal", "t:heal"));

        assertEquals(3, added);
        assertInstanceOf(GenericCommandHelpTopic.class, help.topics.get("/heal"));
        assertInstanceOf(GenericCommandHelpTopic.class, help.topics.get("/t:heal"));
        assertInstanceOf(IndexHelpTopic.class, help.topics.get("T"));
    }

    @Test
    void aBrigadierCommandThatGaveItsLabelWayGetsOnlyTheTopicOfItsNamespacedLabel() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        wrapped("heal", b);
        // T registered heal and gave way: only t:heal is its own
        help.wrappers.put("t:heal", () -> new io.papermc.paper.command.brigadier.PluginVanillaCommandWrapper("t:heal", "d", "/t:heal",
            List.of(), null, t.plugin));

        helpTopics.add(t, List.of("heal", "t:heal"));

        assertNull(help.topics.get("/heal"));
        assertInstanceOf(GenericCommandHelpTopic.class, help.topics.get("/t:heal"));
    }

    @Test
    void ownCommandsGetGenericTopicsAliasTopicsAndAPluginIndex() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.bukkit("foo", "f");
        b.bukkit("bar");

        int added = helpTopics.add(a, List.of("foo", "a:foo", "f", "a:f"));

        assertEquals(3, added);
        assertInstanceOf(GenericCommandHelpTopic.class, help.topics.get("/foo"));
        assertInstanceOf(CommandAliasHelpTopic.class, help.topics.get("/f"));
        var index = assertInstanceOf(IndexHelpTopic.class, help.topics.get("A"));
        assertEquals(List.of(help.topics.get("/foo")), List.copyOf(help.topicsOf(index)));
        assertNull(help.topics.get("/bar"));
    }

    @Test
    void aFactoryOfTheServersKindDecidesTheTopicLikeInTheServer() {
        var a = sim.plugin("A");
        var command = a.bukkit("foo");
        var made = new GenericCommandHelpTopic(command);
        help.factories.put(command.getClass(), c -> made);
        helpTopics.add(a, List.of("foo"));
        assertSame(made, help.topics.get("/foo"));
    }

    @Test
    void unloadingRemovesTheTopicsFactoriesAndIndexOfThePluginAndNothingElse() throws Exception {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.bukkit("foo", "f");
        b.bukkit("bar");
        helpTopics.add(a, List.of("foo", "f"));
        helpTopics.add(b, List.of("bar"));
        var custom = code(a, "topic", "/custom");
        help.add((HelpTopic) custom);
        help.factories.put(a.plain("x").getClass(), (HelpTopicFactory<Command>) code(a, "factory"));
        var mixed = new IndexHelpTopic("Mixed", "m", null, List.of(help.topics.get("/foo"), help.topics.get("/bar")));
        help.add(mixed);
        var bar = help.topics.get("/bar");
        var barIndex = help.topics.get("B");

        var cleaned = cleaner.unload(a);
        int removed = helpTopics.remove(a, cleaned);

        assertEquals(5, removed);
        assertNull(help.topics.get("/foo"));
        assertNull(help.topics.get("/f"));
        assertNull(help.topics.get("A"));
        assertNull(help.topics.get("/custom"));
        assertTrue(help.factories.isEmpty());
        assertSame(bar, help.topics.get("/bar"));
        assertSame(barIndex, help.topics.get("B"));
        assertSame(mixed, help.topics.get("Mixed"));
    }

    @Test
    void aGenericTopicOfAPluginsCommandGoesEvenWhenTheCleanerListedNothing() {
        var a = sim.plugin("A");
        var command = a.bukkit("foo");
        help.add(new GenericCommandHelpTopic(command));
        var cleaned = cleaner.unload(a);
        sim.unlist(a);
        assertEquals(1, helpTopics.remove(a, new CommandCleaner.Result(cleaned.snapshot(), List.of(), List.of(), List.of(), 0, 0, false, List.of())));
        assertFalse(help.topics.containsKey("/foo"));
    }

    @Test
    void aFactoryOfAnotherPluginForTheSameCommandClassSurvivesTheUnloadOfAPluginWithSuchCommands() throws Exception {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.sharedBukkit("foo");
        var keyClass = SharedCmd.class;
        var theirs = (HelpTopicFactory<Command>) code(b, "factory");
        help.factories.put(keyClass, theirs);
        var cleaned = cleaner.unload(a);
        helpTopics.remove(a, cleaned);
        assertSame(theirs, help.factories.get(keyClass));
    }

    @Test
    void anIndexThatIsNotNamedAfterThePluginSurvivesEvenWhenAllItsTopicsAreThePlugins() {
        var a = sim.plugin("A");
        a.bukkit("foo");
        helpTopics.add(a, List.of("foo"));
        var aliases = new IndexHelpTopic("Aliases", "x", null, List.of(help.topics.get("/foo")));
        help.add(aliases);
        var cleaned = cleaner.unload(a);
        helpTopics.remove(a, cleaned);
        assertNull(help.topics.get("A"));
        assertSame(aliases, help.topics.get("Aliases"));
    }

    @Test
    void aPluginThatHelpYmlIgnoresGetsNoTopicsAndTheOthersGetTheirAmendments() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.bukkit("foo");
        b.bukkit("bar");
        help.ignored.add("A");
        assertEquals(0, helpTopics.add(a, List.of("foo")));
        assertNull(help.topics.get("/foo"));
        assertEquals(2, helpTopics.add(b, List.of("bar")));
        assertEquals(List.of("/bar", "B"), help.amended);
    }

    @Test
    void aCommandThatGaveItsLabelAwayGetsNoTopicForThatLabel() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        var theirs = b.makeBukkit("heal");
        var mine = t.makeBukkit("heal");
        help.override.put("heal", theirs);
        help.override.put("t:heal", mine);
        assertEquals(0, helpTopics.add(t, List.of("t:heal")));
        assertNull(help.topics.get("/heal"));
    }

    @Test
    void theTopicsOfTheCommandsThatHeldTheLabelsUntilNowGiveWay() {
        var server = sim.plugin("S");
        var t = sim.plugin("T");
        help.topics.put("/w", new GenericCommandHelpTopic(server.makeBukkit("w")));
        help.topics.put("/msg", new GenericCommandHelpTopic(server.makeBukkit("msg")));
        help.topics.put("/tell", new CommandAliasHelpTopic("/tell", "/msg", null));
        var command = t.bukkit("w", "msg", "tell");

        assertEquals(4, helpTopics.add(t, List.of("w", "t:w", "msg", "t:msg", "tell", "t:tell")));

        assertSame(command, help.commandOf(help.topics.get("/w")));
        assertInstanceOf(CommandAliasHelpTopic.class, help.topics.get("/msg"));
        assertTrue(help.topics.get("/tell").getShortText().contains("/w"), help.topics.get("/tell").getShortText());
    }

    @Test
    void aTopicThatSomebodyWroteStays() {
        var t = sim.plugin("T");
        var written = new IndexHelpTopic("/w", "read me", null, List.of());
        help.topics.put("/w", written);
        t.bukkit("w");
        helpTopics.add(t, List.of("w"));
        assertSame(written, help.topics.get("/w"));
    }

    @Test
    void aFactoryThatThrowsCostsOnlyItsTopicAndIsRecorded() {
        var a = sim.plugin("A");
        var command = a.sharedBukkit("foo");
        help.factories.put(command.getClass(), c -> {
            throw new IllegalStateException("factory of somebody");
        });
        assertEquals(0, helpTopics.add(a, List.of("foo")));
        assertEquals(1, helpTopics.problems().size());
        assertTrue(helpTopics.problems().getFirst().contains("factory of somebody"));
        assertEquals(0, helpTopics.restore(List.of("foo")));
        assertEquals(2, helpTopics.problems().size());
    }

    @Test
    void restoredLabelsGetATopicAgain() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        t.bukkit("heal");
        b.bukkit("heal");
        helpTopics.add(t, List.of("heal"));
        var cleaned = cleaner.unload(t);
        helpTopics.remove(t, cleaned);
        assertNull(help.topics.get("/heal"));

        assertEquals(1, helpTopics.restore(cleaned.restored()));
        var topic = assertInstanceOf(GenericCommandHelpTopic.class, help.topics.get("/b:heal"));
        assertSame(b.plugin, ((org.bukkit.command.PluginIdentifiableCommand) help.commandOf(topic)).getPlugin());
        assertEquals(0, helpTopics.restore(cleaned.restored()));
    }

    private static Object code(Sim.Sp plugin, String method, Object... args) throws Exception {
        var type = plugin.loader.loadClass(PluginCode.class.getName());
        for (Method m : type.getMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length) return m.invoke(null, args);
        }
        throw new NoSuchMethodException(method);
    }

    @Test
    void aRehearsalMakesATopicAnAliasAndAnIndexNowhere() {
        var before = Map.copyOf(help.topics());
        assertEquals(3, HelpRehearsal.run(new org.bukkit.plugin.PluginDescriptionFile("Nobody", "1", "x")));
        assertEquals(before, help.topics());
    }

    /** What a help topic is made for names its owner itself, so the label list without the subtrees gives the same topics. */
    @Test
    void theNamedLabelsAreAllThatHelpNeeds() throws ReflectiveOperationException {
        var sim = new Sim();
        var t = sim.plugin("T");
        t.bukkit("heal", "h");
        t.api("brig", "b");
        t.raw("raw");
        sim.plugin("Other").bukkit("other");
        var cleaner = new CommandCleaner(sim, sim.ledger);
        var all = cleaner.snapshot(t).owned();
        var named = cleaner.namedLabels(t);
        assertTrue(all.containsAll(named), named.toString());
        for (var label : all) {
            if (named.contains(label)) continue;
            var command = sim.knownCommands().get(label);
            assertFalse(t.classOwned(command) || command instanceof org.bukkit.command.PluginIdentifiableCommand, label);
        }
        assertTrue(named.containsAll(List.of("heal", "t:heal", "h", "brig", "t:brig", "b")), named.toString());
        assertFalse(named.contains("raw") || named.contains("other"));
    }

    // ---- topics of a factory, and indexes of an old instance

    /** A library plugin whose factory answers for the commands of others, as WorldEdit's does. */
    private HelpTopic madeByFactory(Sim.Sp library, String name) throws Exception {
        help.factories.put(SharedCmd.class, (HelpTopicFactory<Command>) code(library, "factory"));
        var topic = (HelpTopic) code(library, "topic", name);
        help.add(topic);
        return topic;
    }

    @Test
    void theTopicThatAFactoryOfAnotherPluginMadeGoesWithTheCommand() throws Exception {
        var library = sim.plugin("Library");
        var t = sim.plugin("T");
        t.sharedBukkit("foo");
        madeByFactory(library, "/foo");
        var kept = (HelpTopic) code(library, "topic", "/other");
        help.add(kept);
        assertEquals(1, helpTopics.remove(t, cleaner.unload(t)));
        assertNull(help.topics.get("/foo"));
        assertSame(kept, help.topics.get("/other"), "a label that did not go");
    }

    @Test
    void aTopicThatSomebodyWroteForTheLabelStays() throws Exception {
        var library = sim.plugin("Library");
        var writer = sim.plugin("Writer");
        var t = sim.plugin("T");
        t.sharedBukkit("foo");
        t.sharedBukkit("bar");
        t.bukkit("baz");
        var written = (HelpTopic) code(writer, "topic", "/foo");
        help.add(written);
        madeByFactory(library, "/foo");
        var yaml = new org.bukkit.craftbukkit.help.CustomHelpTopic("/bar", "short", "full", null);
        help.add(yaml);
        var noFactory = (HelpTopic) code(library, "topic", "/baz");
        help.add(noFactory);
        helpTopics.remove(t, cleaner.unload(t));
        assertSame(written, help.topics.get("/foo"), "not of the class loader that made the factory");
        assertSame(yaml, help.topics.get("/bar"), "help.yml");
        assertSame(noFactory, help.topics.get("/baz"), "no factory answers for that command");
    }

    @Test
    void aNewCommandDisplacesTheFactoryMadeTopicOfTheOneBefore() throws Exception {
        var library = sim.plugin("Library");
        var writer = sim.plugin("Writer");
        var t = sim.plugin("T");
        var before = library.sharedBukkit("before");
        madeByFactory(library, "/foo");
        var written = (HelpTopic) code(writer, "topic", "/bar");
        help.add(written);
        t.bukkit("foo");
        t.bukkit("bar");
        helpTopics.add(t, List.of("foo", "bar"), label -> before);
        assertInstanceOf(GenericCommandHelpTopic.class, help.topics.get("/foo"));
        assertSame(written, help.topics.get("/bar"));
    }

    @Test
    void aTopicThatAPluginWithAFactoryWroteByHandStaysForOtherCommands() throws Exception {
        var library = sim.plugin("Library");
        var t = sim.plugin("T");
        var other = library.bukkit("other");
        madeByFactory(library, "/foo");
        var foo = help.topics.get("/foo");
        var bar = (HelpTopic) code(library, "topic", "/bar");
        help.add(bar);
        t.bukkit("foo");
        t.bukkit("bar");
        helpTopics.add(t, List.of("foo", "bar"), label -> label.equals("foo") ? other : null);
        assertSame(foo, help.topics.get("/foo"), "no factory answers for the class of the command before");
        assertSame(bar, help.topics.get("/bar"), "nobody held the label");
    }

    @Test
    void theCommandBeforeIsTheDisplacedOneOrTheOneThatAnUnloadPutThere() {
        var library = sim.plugin("Library");
        var t = sim.plugin("T");
        sim.ledger.beginOperation();
        var before = library.sharedBukkit("foo");
        var node = sim.at("foo");
        assertNull(cleaner.heldBefore(t, "foo"), "nothing known");
        sim.ledger.remember(new CommandLedger.Snapshot("T", java.util.Set.of("foo"), java.util.Set.of(),
            Map.of("foo", new CommandLedger.Restored(node, true, null, library.meta)), new Object()));
        assertSame(before, cleaner.heldBefore(t, "foo"), "what the unload put there");
        var displaced = library.sharedBukkit("bar");
        sim.ledger.record(new CommandLedger.Displacement(t.meta, "foo", node, sim.at("bar"), library.meta, sim.nms));
        assertSame(displaced, cleaner.heldBefore(t, "foo"));
        assertNull(cleaner.heldBefore(t, "other"));
    }

    /** An index of help.yml after its first use: its entries are in a list that is never looked up again. */
    private HelpTopic resolved(String name, String... names) {
        var index = new org.bukkit.craftbukkit.help.CustomIndexHelpTopic(null, name, "", null, List.of(), "");
        index.canSee((org.bukkit.command.CommandSender) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{org.bukkit.command.ConsoleCommandSender.class}, (proxy, method, args) -> null));
        for (var entry : names) help.topicsOf(index).add(help.topics.get(entry));
        help.topics.put(name, index);
        return index;
    }

    private List<String> listed(HelpTopic index) {
        var out = new ArrayList<String>();
        for (var topic : help.topicsOf(index)) {
            assertSame(help.topics.get(topic.getName()), topic, topic.getName());
            out.add(topic.getName());
        }
        return out;
    }

    private void unload(Sim.Sp plugin) {
        helpTopics.remove(plugin, cleaner.unload(plugin));
        sim.unlist(plugin);
    }

    @Test
    void anIndexOfHelpYmlListsTheCommandsAgainAtTheirPlacesAfterAReload() {
        var t = sim.plugin("T");
        t.bukkit("foo", "f");
        t.bukkit("gone");
        helpTopics.add(t, List.of("foo", "f", "gone"));
        help.add(new org.bukkit.craftbukkit.help.CustomHelpTopic("/one", "s", "f", null));
        help.add(new org.bukkit.craftbukkit.help.CustomHelpTopic("/two", "s", "f", null));
        var index = resolved("Market", "/foo", "/one", "T", "/f", "/two", "/gone");
        unload(t);
        assertEquals(List.of("/one", "/two"), listed(index));

        var next = sim.plugin("T");
        next.bukkit("foo", "f");
        helpTopics.add(next, List.of("foo", "f"));
        assertEquals(List.of("/foo", "/one", "T", "/f", "/two"), listed(index));
    }

    @Test
    void whatNoTopicTookThePlaceOfIsForgottenWhenTheOperationEnds() {
        var t = sim.plugin("T");
        t.bukkit("foo");
        helpTopics.add(t, List.of("foo"));
        var index = resolved("Market", "/foo");
        unload(t);
        helpTopics.endOperation();
        var b = sim.plugin("B");
        b.bukkit("foo");
        helpTopics.add(b, List.of("foo"));
        assertEquals(List.of(), listed(index));
    }

    @Test
    void anIndexOfHelpYmlWithTheNameOfThePluginIsNeverRemoved() {
        var t = sim.plugin("T");
        t.bukkit("foo");
        helpTopics.add(t, List.of("foo"));
        var index = resolved("T", "/foo");
        unload(t);
        assertSame(index, help.topics.get("T"));
        assertEquals(List.of(), listed(index));

        var next = sim.plugin("T");
        next.bukkit("foo");
        helpTopics.add(next, List.of("foo"));
        assertEquals(List.of("/foo"), listed(index));
    }

    @Test
    void anIndexOfAnotherPluginListsTheCommandAgainButNotThatOfSomebodyElse() {
        var t = sim.plugin("T");
        t.bukkit("foo");
        helpTopics.add(t, List.of("foo"));
        var list = new ArrayList<HelpTopic>(List.of(help.topics.get("/foo")));
        var theirs = new IndexHelpTopic("Theirs", "", null, list);
        help.add(theirs);
        unload(t);
        assertEquals(List.of(), list);
        var b = sim.plugin("B");
        b.bukkit("foo");
        helpTopics.add(b, List.of("foo"));
        helpTopics.restore(List.of("foo"));
        assertEquals(List.of(), list);
        unload(b);

        var next = sim.plugin("T");
        next.bukkit("foo");
        helpTopics.add(next, List.of("foo"));
        assertEquals(List.of("/foo"), listed(theirs));
    }

    @Test
    void anIndexOfHelpYmlFollowsTheLabelToTheTwinAndBack() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        t.bukkit("foo");
        helpTopics.add(t, List.of("foo"));
        var index = resolved("Market", "/foo");
        unload(t);
        help.override.put("foo", b.makeBukkit("foo"));
        assertEquals(1, helpTopics.restore(List.of("foo")));
        assertEquals(List.of("/foo"), listed(index));

        help.override.clear();
        var next = sim.plugin("T");
        next.bukkit("foo");
        helpTopics.add(next, List.of("foo"));
        assertEquals(List.of("/foo"), listed(index));
    }

    @Test
    void anIndexLetsGoOfTheIndexOfThePluginWhateverTheOrder() {
        var t = sim.plugin("T");
        t.bukkit("foo");
        helpTopics.add(t, List.of("foo"));
        var index = resolved("A-first", "T");
        unload(t);
        assertEquals(List.of(), List.copyOf(help.topicsOf(index)));
    }

    @Test
    void whatAnIndexLetGoOfKeepsNeitherTheIndexNorTheTopic() throws Exception {
        var t = sim.plugin("T");
        var old = (HelpTopic) code(t, "topic", "/custom");
        help.add(old);
        var topic = new java.lang.ref.WeakReference<>(old);
        old = null;
        var index = new java.lang.ref.WeakReference<>(resolved("Market", "/custom"));
        unload(t);
        assertEquals(List.of(), List.copyOf(help.topicsOf(index.get())));
        help.topics.clear();
        for (int i = 0; i < 50 && (topic.get() != null || index.get() != null); i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(topic.get());
        assertNull(index.get());
    }

    @Test
    void theIndexOfThePluginGoesAlsoWhenATopicOfItWasReplacedOrRemovedBefore() {
        for (var how : List.of("replaced", "removed", "none")) {
            help.topics.clear();
            var t = sim.plugin("T" + how);
            t.bukkit("foo" + how);
            t.bukkit("bar" + how);
            helpTopics.add(t, List.of("foo" + how, "bar" + how));
            var index = help.topics.get("T" + how);
            assertInstanceOf(IndexHelpTopic.class, index);
            if (how.equals("replaced")) help.topics.put("/foo" + how, new org.bukkit.craftbukkit.help.CustomHelpTopic("/foo" + how, "s", "f", null));
            if (how.equals("removed")) help.topics.remove("/foo" + how);
            helpTopics.remove(t, cleaner.unload(t));
            sim.unlist(t);
            assertNull(help.topics.get("T" + how), how);
        }
    }

    @Test
    void theIndexOfThePluginGoesWhenItListsTopicsThatAreNotInTheMapAnyMore() throws Exception {
        var library = sim.plugin("Library");
        var t = sim.plugin("T");
        t.bukkit("foo");
        helpTopics.add(t, List.of("foo"));
        var replaced = (HelpTopic) code(library, "topic", "/gone");
        help.topics.put("T", new IndexHelpTopic("T", "", null, List.of(help.topics.get("/foo"), replaced)));
        help.add(new org.bukkit.craftbukkit.help.CustomHelpTopic("/gone", "s", "f", null));
        helpTopics.remove(t, cleaner.unload(t));
        assertNull(help.topics.get("T"));
        assertTrue(help.topics.containsKey("/gone"));
    }

    @Test
    void anIndexOfThePluginThatListsSomethingLiveStaysWithoutTheRest() {
        var t = sim.plugin("T");
        t.bukkit("foo");
        helpTopics.add(t, List.of("foo"));
        var live = new org.bukkit.craftbukkit.help.CustomHelpTopic("/live", "s", "f", null);
        help.add(live);
        help.topics.put("T", new IndexHelpTopic("T", "", null, new ArrayList<>(List.of(help.topics.get("/foo"), live))));
        helpTopics.remove(t, cleaner.unload(t));
        assertEquals(List.of(live), List.copyOf(help.topicsOf(help.topics.get("T"))));
    }

    @Test
    void anIndexOfSomebodyElseLetsGoOfTheTopicsOfThePlugin() {
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.bukkit("foo");
        b.bukkit("bar");
        helpTopics.add(t, List.of("foo"));
        helpTopics.add(b, List.of("bar"));
        var bar = help.topics.get("/bar");
        var old = new GenericCommandHelpTopic(sim.commandMap.getCommand("foo"));
        var set = new java.util.TreeSet<HelpTopic>(java.util.Comparator.comparing(HelpTopic::getName));
        set.addAll(List.of(old, bar));
        help.add(new IndexHelpTopic("Mixed", "m", null, set));
        help.add(new IndexHelpTopic("Fixed", "m", null, List.of(help.topics.get("/foo"), bar)));
        helpTopics.remove(t, cleaner.unload(t));
        assertEquals(List.of(bar), List.copyOf(set), "also one that was never in the map");
        assertTrue(help.topics.containsKey("Mixed"));
        assertEquals(1, helpTopics.problems().size(), helpTopics.problems().toString());
        assertTrue(helpTopics.problems().getFirst().startsWith("Fixed"), "a list that cannot be changed is named");
    }
}
