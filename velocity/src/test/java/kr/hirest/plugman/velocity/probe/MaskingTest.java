package kr.hirest.plugman.velocity.probe;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review finding 14: names that a plugin chooses may carry secrets; they are shortened and cut before they are shown. */
class MaskingTest {
    @Test
    void ordinaryNamesStayAsTheyAre() {
        for (var name : List.of("worker-1", "HikariPool-1 housekeeper", "Craft Scheduler Thread - 4", "plugman:channel", "pool-3-thread-12")) {
            assertEquals(name, Masking.safe(name));
        }
    }

    @Test
    void anythingWithASchemeOrAHostPartOrALongTokenIsCut() {
        for (var secret : List.of("jdbc:mysql://user:hunter2@db.example.com:3306/app", "http://example.com/x", "mail admin@example.com now",
            "token QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo=", "key 0123456789abcdef0123456789abcdef", "jwt eyJhbGciOiJIUzI1NiJ9-eyJzdWIiOiJ4In0_abcdefghij")) {
            var shown = Masking.safe(secret);
            assertFalse(shown.contains("://") || shown.contains("hunter2") || shown.contains("example") || shown.contains("QUJDRE") || shown.contains("0123456789abcdef")
                || shown.contains("eyJ"), secret + " -> " + shown);
        }
    }

    @Test
    void longTextIsShortened() {
        var shown = Masking.safe("a b ".repeat(100));
        assertTrue(shown.length() <= Masking.MAX_LENGTH, shown);
        assertTrue(shown.endsWith("..."));
    }
}
