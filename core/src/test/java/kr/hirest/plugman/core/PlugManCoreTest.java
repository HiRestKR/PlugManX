package kr.hirest.plugman.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class PlugManCoreTest {
    @Test
    void versionIsExpanded() {
        assertTrue(PlugManCore.VERSION.matches("\\d+\\.\\d+\\.\\d+"), PlugManCore.VERSION);
    }
}
