package kr.hirest.plugman.velocity;

import kr.hirest.plugman.core.PlugManCore;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DescriptorTest {
    @Test
    void descriptorNamesIdMainClassAndVersion() throws IOException {
        String text;
        try (var in = DescriptorTest.class.getResourceAsStream("/velocity-plugin.json")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(text.contains("\"id\": \"plugmanvelocity\""));
        assertTrue(text.contains("\"main\": \"kr.hirest.plugman.velocity.PlugManVelocity\""));
        assertTrue(text.contains("\"version\": \"" + PlugManCore.VERSION + "\""));
    }
}
