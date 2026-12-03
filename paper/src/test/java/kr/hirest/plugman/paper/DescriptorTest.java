package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.PlugManCore;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DescriptorTest {
    @Test
    void descriptorNamesMainClassVersionAndNewPermissions() throws IOException {
        String text;
        try (var in = DescriptorTest.class.getResourceAsStream("/paper-plugin.yml")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        var lines = text.lines().toList();
        assertTrue(lines.contains("main: kr.hirest.plugman.paper.PlugManPaper"));
        assertTrue(lines.contains("version: \"" + PlugManCore.VERSION + "\""));
        for (var node : List.of("plugman.dryrun", "plugman.report", "plugman.gui", "plugman.reload.all")) {
            assertTrue(lines.contains("  " + node + ":"), node);
            assertTrue(lines.contains("      " + node + ": true"), node);
        }
    }
}
