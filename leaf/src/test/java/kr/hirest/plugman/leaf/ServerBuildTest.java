package kr.hirest.plugman.leaf;

import io.papermc.paper.ServerBuildInfo;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.SelfCheck;
import net.kyori.adventure.key.Key;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerBuildTest {
    private static final SelfCheck OK = new SelfCheck(true, List.of(), List.of(), "running");
    private static final String OWN = "winds-studio:leaf";

    private static ServerBuild build(String brand, String name, String version, int number) {
        return ServerBuild.of((ServerBuildInfo) Proxy.newProxyInstance(ServerBuildInfo.class.getClassLoader(), new Class<?>[]{ServerBuildInfo.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "brandId" -> Key.key(brand);
                case "brandName" -> name;
                case "minecraftVersionId" -> version;
                case "buildNumber" -> number < 0 ? OptionalInt.empty() : OptionalInt.of(number);
                case "asString" -> version + "-" + (number < 0 ? "DEV" : number) + "-abc";
                default -> throw new AssertionError(method.toString());
            }));
    }

    @Test
    void onlyTheBuildsThatWereCheckedAreVerified() {
        assertTrue(build(OWN, "Leaf", "26.3", 22).verified());
        assertTrue(build(OWN, "Leaf", "26.3", 39).verified());
        assertFalse(build(OWN, "Leaf", "26.3", 23).verified(), "between them");
        assertFalse(build(OWN, "Leaf", "26.3", 40).verified());
        assertFalse(build(OWN, "Leaf", "26.3", -1).verified(), "a development build");
        assertFalse(build(OWN, "Leaf", "26.2", 39).verified());
        assertFalse(build("purpurmc:purpur", "Purpur", "26.3", 39).verified(), "the number of another project");
    }

    @Test
    void aBuildIsToldWithItsBrand() {
        assertEquals("Purpur 26.3-2500-abc", build("purpurmc:purpur", "Purpur", "26.3", 2500).text());
        assertEquals("Leaf 26.3-DEV-abc", build(OWN, "Leaf", "26.3", -1).text());
    }

    @Test
    void anotherBuildIsReportedUnlessTheConfigOrTheSelfCheckSaysNo() {
        var next = build(OWN, "Leaf", "26.3", 40);
        assertEquals(List.of(Reason.of(MessageKey.START_UNVERIFIED, "Leaf 26.3-40-abc", "Leaf 26.3-22, Leaf 26.3-39")), StartupLines.of(OK, next, true));
        assertEquals(List.of(), StartupLines.of(OK, next, false));
        assertEquals(List.of(), StartupLines.of(OK, build(OWN, "Leaf", "26.3", 39), true));
        assertEquals(List.of(), StartupLines.of(new SelfCheck(false, List.of("x"), List.of(), "running"), next, true));
    }
}
