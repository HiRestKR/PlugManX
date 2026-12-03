package kr.hirest.plugman.paper.check;

import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.paper.check.fixture.CanaryFlag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WrongListTest {
    private static final String MANAGER = "io.papermc.paper.plugin.manager.PaperPluginManagerImpl";
    private static final String RUNNER = "io.papermc.paper.plugin.lifecycle.event.LifecycleEventRunner";
    private static final String CANARY = "kr.hirest.plugman.paper.check.fixture.Canary";

    private static SelfCheck check(String section, String... lines) {
        var list = MemberList.parse(section + "\n" + String.join("\n", lines));
        return InternalsSelfCheck.run(WrongListTest.class.getClassLoader(), list, "test build");
    }

    @Test
    void everyKindOfDefectIsNamedPrecisely() {
        var result = check("@required",
            "class io.papermc.paper.NoSuchThing",
            "field priv " + MANAGER + " nothere Object",
            "field priv " + MANAGER + " instanceManager String",
            "method pub " + MANAGER + " disableNothing (Plugin) void",
            "method pub " + MANAGER + " disablePlugin (String) void",
            "method pub " + MANAGER + " disablePlugin (Plugin) boolean",
            "ctor pub io.papermc.paper.plugin.entrypoint.dependency.BootstrapMetaDependencyTree (String)",
            "field pub " + RUNNER + " INSTANCE LifecycleEventRunner",
            "field pub static " + MANAGER + " instanceManager PaperPluginInstanceManager");
        assertFalse(result.ok());
        assertEquals(List.of(
            "io.papermc.paper.NoSuchThing: class missing",
            MANAGER + "#nothere: field missing",
            MANAGER + "#instanceManager: type is PaperPluginInstanceManager, expected String",
            MANAGER + "#disableNothing: method missing",
            MANAGER + "#disablePlugin(String): method missing, found [(Plugin)]",
            MANAGER + "#disablePlugin(Plugin): returns void, expected boolean",
            "io.papermc.paper.plugin.entrypoint.dependency.BootstrapMetaDependencyTree#<init>(String): constructor missing, found [(), (MutableGraph)]",
            RUNNER + "#INSTANCE: is static, expected not static",
            MANAGER + "#instanceManager: field missing"
        ), result.missingRequired());
        assertEquals(List.of(), result.missingOptional());
        assertEquals("test build", result.verifiedAgainst());
    }

    @Test
    void aWrongOptionalMemberKeepsTheCheckOk() {
        var result = check("@required\nclass org.bukkit.Bukkit\n@optional",
            "field priv " + MANAGER + " nothere Object", "class io.papermc.paper.NoSuchThing");
        assertTrue(result.ok());
        assertEquals(List.of(), result.missingRequired());
        assertEquals(List.of(MANAGER + "#nothere: field missing", "io.papermc.paper.NoSuchThing: class missing"), result.missingOptional());
    }

    @Test
    void aGoodListIsOk() {
        var result = check("@required",
            "field priv " + MANAGER + " instanceManager PaperPluginInstanceManager",
            "method pub " + MANAGER + " disablePlugin (Plugin) void",
            "method pub " + MANAGER + " disablePlugin (*)");
        assertTrue(result.ok(), result.missingRequired().toString());
    }

    @Test
    void noServerClassIsInitialisedByTheCheck() {
        CanaryFlag.initialised = false;
        var result = check("@required",
            "field priv static " + CANARY + " hidden Object",
            "field priv " + CANARY + " visible Object",
            "method priv " + CANARY + " secret () void",
            "field priv " + CANARY + " absent Object");
        assertEquals(List.of(CANARY + "#absent: field missing"), result.missingRequired());
        assertFalse(CanaryFlag.initialised, "the self-check initialised a class");
        try {
            Class.forName(CANARY, true, WrongListTest.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
        assertTrue(CanaryFlag.initialised, "control: forName with initialisation must set the flag");
    }
}
