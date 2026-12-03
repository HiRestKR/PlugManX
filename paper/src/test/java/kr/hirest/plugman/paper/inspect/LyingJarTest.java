package kr.hirest.plugman.paper.inspect;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.platform.InvalidPluginException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static kr.hirest.plugman.paper.inspect.Jars.Cls;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A zip header that lies about the size of an entry must not make the scan read more than its limit (review 18). */
class LyingJarTest {
    private static final long LIMIT = 1 << 20;
    private final PaperJarInspector inspector = new PaperJarInspector(running -> List.of(), (registry, key) -> true, Jars.API, line -> { },
        new JarScan.Limits(JarScan.MAX_CLASSES, LIMIT));

    @TempDir
    Path dir;

    @Test
    void aClassThatInflatesToMoreThanItsHeaderSaysIsRefusedAtTheLimitNotAfterReadingAllOfIt() throws IOException {
        var base = Jars.with(Jars.plugin("P", "a.Main", ""), Cls.of("a.Main"));
        var jar = Jars.lying(dir.resolve("lying.jar"), base, "a/Big.class", 64 << 20, 100);
        var e = assertThrows(InvalidPluginException.class, () -> inspector.inspect(jar, Op.LOAD, Optional.empty()));
        assertTrue(e.getMessage().startsWith("jar is too large to inspect"), e.getMessage());
    }

    @Test
    void theClassBytesThatAreHonestlyDeclaredAreCountedBeforeAnythingIsRead() throws IOException {
        var entries = new java.util.LinkedHashMap<>(Jars.with(Jars.plugin("P", "a.Main", ""), Cls.of("a.Main")));
        entries.put("a/Big.class", new byte[(int) LIMIT + 10]);
        var jar = Jars.jar(dir.resolve("big.jar"), entries);
        assertThrows(InvalidPluginException.class, () -> inspector.inspect(jar, Op.LOAD, Optional.empty()));
    }

    @Test
    void aDescriptorThatInflatesPastItsLimitIsRefused() throws IOException {
        var jar = Jars.lying(dir.resolve("descriptor.jar"), Map.of("a/Main.class", Cls.of("a.Main").bytes()), "plugin.yml", 4 << 20, 10);
        var e = assertThrows(InvalidPluginException.class, () -> inspector.descriptor(jar));
        assertTrue(e.getMessage().contains("larger than 1 MB"), e.getMessage());
        assertEquals(InvalidPluginException.class, assertThrows(IOException.class, () -> inspector.inspect(jar, Op.LOAD, Optional.empty())).getClass());
    }
}
