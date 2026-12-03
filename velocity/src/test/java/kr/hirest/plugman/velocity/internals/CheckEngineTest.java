package kr.hirest.plugman.velocity.internals;

import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.velocity.internals.fixture.CanaryFlag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The check itself, against fixture classes of this test source set, so it runs without the proxy jar. */
class CheckEngineTest {
    private static final String TARGET = "kr.hirest.plugman.velocity.internals.fixture.Target";
    private static final String CANARY = "kr.hirest.plugman.velocity.internals.fixture.Canary";

    private static SelfCheck check(String section, String... lines) {
        return VelocitySelfCheck.run(CheckEngineTest.class.getClassLoader(), MemberList.parse(section + "\n" + String.join("\n", lines)), "test build");
    }

    @Test
    void parsesEveryKindOfLine() {
        var list = MemberList.parse("""
            # comment
            @required
            class a.B
            field static a.B x Map
            setter a.B y Set
            method a.B m (A,B[]) void
            method static a.B n (*)
            ctor a.B (int)
            @optional
            field a.B z Object
            """);
        assertEquals(7, list.size());
        assertTrue(list.get(1).isStatic());
        assertEquals(Member.Kind.SETTER, list.get(2).kind());
        assertEquals("a.B#y=", list.get(2).key());
        assertEquals("(A,B[])", list.get(3).params());
        assertEquals(Member.ANY, list.get(4).params());
        assertEquals("a.B#<init>", list.get(5).key());
        assertTrue(list.get(5).required());
        assertFalse(list.get(6).required());
    }

    @Test
    void badLinesAreRejectedWithTheLine() {
        assertThrows(IllegalArgumentException.class, () -> MemberList.parse("field a.B x Map"));
        for (var bad : List.of("field a.B x", "field a.B x Map extra", "method a.B m void", "thing a.B", "ctor a.B")) {
            var e = assertThrows(IllegalArgumentException.class, () -> MemberList.parse("@required\n" + bad));
            assertTrue(e.getMessage().contains(bad), e.getMessage());
        }
    }

    @Test
    void everyKindOfDefectIsNamedPrecisely() {
        var result = check("@required",
            "class kr.hirest.NoSuchThing",
            "field " + TARGET + " nothere Object",
            "field " + TARGET + " table String",
            "field static " + TARGET + " table Map",
            "setter " + TARGET + " nothere Map",
            "method " + TARGET + " run (int) void",
            "method " + TARGET + " run (String) boolean",
            "method " + TARGET + " gone () void",
            "method static " + TARGET + " run (String) void",
            "ctor " + TARGET + " (int)");
        assertFalse(result.ok());
        assertEquals(List.of(
            "kr.hirest.NoSuchThing: class missing",
            TARGET + "#nothere: field missing",
            TARGET + "#table: type is Map, expected String",
            TARGET + "#table: is not static, expected static",
            TARGET + "#nothere=: field missing",
            TARGET + "#run(int): method missing, found [(String)]",
            TARGET + "#run(String): returns void, expected boolean",
            TARGET + "#gone: method missing",
            TARGET + "#run: is not static, expected static",
            TARGET + "#<init>(int): constructor missing, found [(String)]"
        ), result.missingRequired());
        assertEquals(List.of(), result.missingOptional());
        assertEquals("test build", result.verifiedAgainst());
    }

    @Test
    void aGoodListIsOkAlsoForPrivateFinalAndInheritedMembers() {
        var result = check("@required",
            "class " + TARGET,
            "field " + TARGET + " table Map",
            "setter " + TARGET + " table Map",
            "field static " + TARGET + " hidden Object",
            "method " + TARGET + " run (String) void",
            "method " + TARGET + " count (String,int) int",
            "method " + TARGET + " hashCode () int",
            "method " + TARGET + " run (*)",
            "ctor " + TARGET + " (String)");
        assertTrue(result.ok(), result.missingRequired().toString());
    }

    @Test
    void aWrongOptionalMemberKeepsTheCheckOk() {
        var result = check("@required\nclass " + TARGET + "\n@optional", "field " + TARGET + " nothere Object", "class kr.hirest.NoSuchThing");
        assertTrue(result.ok());
        assertEquals(List.of(TARGET + "#nothere: field missing", "kr.hirest.NoSuchThing: class missing"), result.missingOptional());
    }

    @Test
    void noProxyClassIsInitialisedByTheCheck() throws ClassNotFoundException {
        CanaryFlag.initialised = false;
        var result = check("@required",
            "field static " + CANARY + " hidden Object",
            "field " + CANARY + " visible Object",
            "method " + CANARY + " secret () void",
            "field " + CANARY + " absent Object");
        assertEquals(List.of(CANARY + "#absent: field missing"), result.missingRequired());
        assertFalse(CanaryFlag.initialised, "the self-check initialised a class");
        Class.forName(CANARY, true, CheckEngineTest.class.getClassLoader());
        assertTrue(CanaryFlag.initialised, "control: forName with initialisation must set the flag");
    }

    @Test
    void theVersionLineMustBeA4_3Build() {
        assertTrue(LiveChecks.version("4.3.1-SNAPSHOT (git-abc-b45)").isEmpty());
        assertEquals("functional: the proxy version is 4.4.0, PlugManX Velocity is made for 4.3.x", LiveChecks.version("4.4.0").orElseThrow());
        assertEquals("functional: the proxy version is 3.4.0-SNAPSHOT, PlugManX Velocity is made for 4.3.x", LiveChecks.version("3.4.0-SNAPSHOT").orElseThrow());
    }
}
