package kr.hirest.plugman.paper;

import io.papermc.paper.ServerBuildInfo;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.SelfCheck;
import net.kyori.adventure.key.Key;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerBuildTest {
    private static final SelfCheck OK = new SelfCheck(true, List.of(), List.of(), "running");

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
    void onlyThePaperBuildOfTheDevBundleIsVerified() {
        assertTrue(build("papermc:paper", "Paper", "26.3", 271).verified());
        assertFalse(build("papermc:paper", "Paper", "26.3", 272).verified());
        assertFalse(build("papermc:paper", "Paper", "26.3", -1).verified(), "a development build");
        assertFalse(build("papermc:paper", "Paper", "26.2", 271).verified());
        assertFalse(build("purpurmc:purpur", "Purpur", "26.3", 271).verified(), "the number of another project");
    }

    @Test
    void aBuildIsToldWithItsBrand() {
        assertEquals("AdvancedSlimePaper 26.3-17471-abc", build("infernalsuite:advancedslimepaper", "AdvancedSlimePaper", "26.3", 17471).text());
        assertEquals("Paper 26.3-DEV-abc", build("papermc:paper", "Paper", "26.3", -1).text());
    }

    @Test
    void theVerifiedBuildIsTheOneTheJarIsCompiledAgainst() throws IOException {
        var bundle = Files.readAllLines(Path.of("../gradle.properties")).stream().filter(line -> line.startsWith("paperDevBundle=")).toList();
        assertEquals(1, bundle.size());
        assertTrue(bundle.getFirst().startsWith("paperDevBundle=" + ServerBuild.VERIFIED_VERSION + ".build." + ServerBuild.VERIFIED_BUILD + "-"), bundle.getFirst());
    }

    @Test
    void anotherBuildIsReportedUnlessTheConfigOrTheSelfCheckSaysNo() {
        var fork = build("purpurmc:purpur", "Purpur", "26.3", 2500);
        assertEquals(List.of(Reason.of(MessageKey.START_UNVERIFIED, "Purpur 26.3-2500-abc", "Paper 26.3-271")), StartupLines.of(OK, fork, true));
        assertEquals(List.of(), StartupLines.of(OK, fork, false));
        assertEquals(List.of(), StartupLines.of(OK, build("papermc:paper", "Paper", "26.3", 271), true));
        assertEquals(List.of(), StartupLines.of(new SelfCheck(false, List.of("x"), List.of(), "running"), fork, true));
    }
}
