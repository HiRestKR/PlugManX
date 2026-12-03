package kr.hirest.plugman.paper.engine;

import java.util.List;

/** Names that a plugin needs and nobody supplies; the message lists them. */
final class MissingDependencies extends Exception {
    MissingDependencies(List<String> names) {
        super(String.join(", ", names));
    }
}
