package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.paper.clean.GoalCleaner;
import kr.hirest.plugman.paper.testkit.ClassFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The class-header rules that narrow the cleaners' loaded-class checks: what a class must declare to be a candidate. */
class ClassCandidatesTest {
    private static final String EVENT = "org/bukkit/event/Event";
    private static final String PAPER_GOAL = "com/destroystokyo/paper/entity/ai/Goal";
    private static final String SERVER_GOAL = "net/minecraft/world/entity/ai/goal/Goal";
    private static final String OBJECT = "java/lang/Object";

    @TempDir
    Path folder;

    private final Map<String, byte[]> classes = new LinkedHashMap<>();

    private void add(String name, byte[] bytes) {
        classes.put(name + ".class", bytes);
    }

    private ClassCandidates.Found scan(ClassCandidates.Outside outside) throws IOException {
        try (var jar = new JarFile(ClassFactory.jar(folder.resolve("p" + classes.size() + ".jar"), classes).toFile())) {
            return ClassCandidates.scan(jar, outside);
        }
    }

    @Test
    void anEventIsACandidateWhenItDeclaresTheStaticAccessorItself() throws IOException {
        add("t/Own", ClassFactory.withList("t/Own", EVENT));
        add("t/Bare", ClassFactory.plain("t/Bare", EVENT));
        add("t/Parent", ClassFactory.withList("t/Parent", EVENT));
        add("t/Child", ClassFactory.plain("t/Child", "t/Parent"));
        var found = scan(ClassCandidates.UNKNOWN);
        assertEquals(List.of("t.Own", "t.Parent"), found.events(), "the child of an abstract parent keeps nothing of its own: the parent is asked");
    }

    @Test
    void interfacesRecordsAndEnumsAreJudgedByTheirHeaderToo() throws IOException {
        add("t/Iface", ClassFactory.accessorOnly("t/Iface", OBJECT, true));
        add("t/Rec", ClassFactory.accessorOnly("t/Rec", "java/lang/Record", false));
        add("t/Mode", ClassFactory.plain("t/Mode", "java/lang/Enum"));
        add("t/Plain", ClassFactory.plain("t/Plain", OBJECT));
        assertEquals(List.of("t.Iface", "t.Rec"), scan(ClassCandidates.UNKNOWN).events());
    }

    @Test
    void aGoalIsFoundThroughTheChainOfTheJar() throws IOException {
        add("t/First", ClassFactory.plain("t/First", OBJECT, PAPER_GOAL));
        add("t/Second", ClassFactory.plain("t/Second", "t/First"));
        add("t/Third", ClassFactory.plain("t/Third", "t/Second"));
        add("t/Server", ClassFactory.plain("t/Server", SERVER_GOAL));
        add("t/Plain", ClassFactory.plain("t/Plain", OBJECT, "java/lang/Runnable"));
        add("t/PlainChild", ClassFactory.plain("t/PlainChild", "t/Plain"));
        assertEquals(List.of("t.First", "t.Second", "t.Server", "t.Third"), scan(ClassCandidates.UNKNOWN).goals());
    }

    @Test
    void aClassOutsideTheJarIsAskedOnceAndItsAnswerDecides() throws IOException {
        add("t/Lib", ClassFactory.plain("t/Lib", "lib/Base"));
        add("t/LibChild", ClassFactory.plain("t/LibChild", "t/Lib"));
        add("t/Other", ClassFactory.plain("t/Other", "lib/Other"));
        add("t/Again", ClassFactory.plain("t/Again", "lib/Base"));
        var asked = new java.util.ArrayList<String>();
        var found = scan(name -> {
            asked.add(name);
            return name.equals("lib/Base") ? ClassCandidates.Verdict.GOAL : ClassCandidates.Verdict.NOT_GOAL;
        });
        assertEquals(List.of("t.Again", "t.Lib", "t.LibChild"), found.goals());
        assertEquals(2, asked.size(), "one question per name");
        assertEquals(List.of("t.Again", "t.Lib", "t.LibChild", "t.Other"), scan(ClassCandidates.UNKNOWN).goals(), "unknown is the safe side");
    }

    @Test
    void aQuestionThatFailsIsTheSafeSide() throws IOException {
        add("t/Lib", ClassFactory.plain("t/Lib", "lib/Base"));
        assertEquals(List.of("t.Lib"), scan(name -> {
            throw new IllegalStateException("cannot be asked");
        }).goals());
    }

    @Test
    void theServerPackageNotTheClassNameMarksAGoalSoBothMappingsMatch() throws IOException {
        add("t/Mojang", ClassFactory.plain("t/Mojang", "net/minecraft/world/entity/ai/goal/MeleeAttackGoal"));
        add("t/Spigot", ClassFactory.plain("t/Spigot", "net/minecraft/world/entity/ai/goal/PathfinderGoalMeleeAttack"));
        add("t/Zombie", ClassFactory.plain("t/Zombie", "net/minecraft/world/entity/Mob"));
        add("t/Reobf", ClassFactory.plain("t/Reobf", "net/minecraft/world/entity/EntityInsentient"));
        var found = scan(GoalCleaner.serverClasses());
        assertEquals(List.of("t.Mojang", "t.Reobf", "t.Spigot"), found.goals(),
            "a server class that is no goal is cleared, the other mapping's name cannot be told and stays");
    }

    @Test
    void aClassThatCannotBeReadIsACandidateAndSoIsEverythingBelowIt() throws IOException {
        add("t/Bad", new byte[]{1, 2, 3});
        add("t/Below", ClassFactory.plain("t/Below", "t/Bad"));
        add("t/Fine", ClassFactory.plain("t/Fine", OBJECT));
        var found = scan(ClassCandidates.UNKNOWN);
        assertEquals(List.of("t.Bad"), found.events());
        assertEquals(List.of("t.Bad", "t.Below"), found.goals());
    }

    @Test
    void metaInfoAndInfoClassesAreNoClasses() throws IOException {
        add("t/A", ClassFactory.plain("t/A", OBJECT));
        classes.put("module-info.class", new byte[]{1});
        classes.put("t/package-info.class", new byte[]{1});
        classes.put("META-INF/versions/9/t/B.class", new byte[]{1});
        classes.put("notes.txt", new byte[]{1});
        assertEquals(List.of(), scan(ClassCandidates.UNKNOWN).events());
        assertEquals(List.of(), scan(ClassCandidates.UNKNOWN).goals());
    }

    @Test
    void noJarOrAClosedJarLeavesNothingKnown() throws IOException {
        add("t/A", ClassFactory.plain("t/A", OBJECT));
        assertThrows(IOException.class, () -> ClassCandidates.scan(null, ClassCandidates.UNKNOWN));
        var jar = new JarFile(ClassFactory.jar(folder.resolve("closed.jar"), classes).toFile());
        jar.close();
        assertThrows(IOException.class, () -> ClassCandidates.scan(jar, ClassCandidates.UNKNOWN));
    }
}
