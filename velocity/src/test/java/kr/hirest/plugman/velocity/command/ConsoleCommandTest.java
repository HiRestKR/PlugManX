package kr.hirest.plugman.velocity.command;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsoleCommandTest {
    @Test
    void theShortNamesOfTheConsoleAreRedirected() {
        assertEquals(Optional.of("plugmanvelocity"), ConsoleCommand.redirect("plugman"));
        assertEquals(Optional.of("plugmanvelocity deps Example"), ConsoleCommand.redirect("plugman deps Example"));
        assertEquals(Optional.of("plugmanvelocity list"), ConsoleCommand.redirect(" /PLUGMAN list"));
        assertEquals(Optional.of("plugmanvelocity reload all confirm"), ConsoleCommand.redirect("plm reload all confirm"));
        assertEquals(Optional.of("plugmanvelocity "), ConsoleCommand.redirect("plm "));
    }

    @Test
    void otherCommandsAreLeftAlone() {
        for (var line : new String[] {"plugmanager list", "plugins", "plugmanvelocity list", "plmx", "", "/", null}) {
            assertEquals(Optional.empty(), ConsoleCommand.redirect(line), line);
        }
    }
}
