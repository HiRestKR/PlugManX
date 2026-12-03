package kr.hirest.plugman.core.command;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * One command that may run: permission, flags and number of words are checked. Everything that is asked of the actor was
 * asked on its own thread, so a handler can work on any thread and after the actor left.
 *
 * @param permitted the commands the actor may run; filled for help only
 */
record Call(Sub sub, Args args, Reply reply, Set<Sub> permitted, Optional<UUID> player) {
}
