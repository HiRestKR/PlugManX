package kr.hirest.plugman.paper.check;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shipped list and {@link Internals} against the dev bundle on the test class path, which the jar is built against. */
class StandardListTest {
    private static final ClassLoader SERVER = StandardListTest.class.getClassLoader();

    @Test
    void listHasNoDuplicateLinesAndBothSections() {
        var list = MemberList.standard();
        assertTrue(list.size() > 200, "size " + list.size());
        assertEquals(list.size(), list.stream().distinct().count());
        assertTrue(list.stream().anyMatch(Member::required));
        assertTrue(list.stream().anyMatch(m -> !m.required()));
    }

    @Test
    void everyMemberOfTheListIsPresentInTheDevBundle() {
        var result = InternalsSelfCheck.run(SERVER, MemberList.standard(), "dev bundle");
        assertEquals(List.of(), result.missingRequired());
        assertEquals(List.of(), result.missingOptional());
        assertTrue(result.ok());
    }

    @Test
    void internalsHoldExactlyThePrivateMembersOfTheList() {
        var internals = InternalsGate.open(InternalsSelfCheck.run(SERVER, MemberList.standard(), "dev bundle"))
            .internals().orElseThrow();
        Map<String, Boolean> expected = MemberList.standard().stream()
            .filter(m -> m.priv() && m.kind() != Member.Kind.CLASS)
            .collect(Collectors.toMap(Member::key, Member::required, (a, b) -> {
                assertEquals(a, b);
                return a;
            }, LinkedHashMap::new));
        var actual = internals.handleKeys();
        assertEquals(Set.of(), difference(expected.keySet(), actual.keySet()), "in the list, but no handle");
        assertEquals(Set.of(), difference(actual.keySet(), expected.keySet()), "a handle, but not in the list");
        var flags = new java.util.TreeSet<String>();
        expected.forEach((key, required) -> {
            if (!required.equals(actual.get(key))) flags.add(key + (required ? " is required in the list" : " is optional in the list"));
        });
        assertEquals(Set.of(), flags, "required flags differ");
        assertEquals(Set.of(), internals.absentOptional());
    }

    private static Set<String> difference(Set<String> a, Set<String> b) {
        var rest = new java.util.TreeSet<>(a);
        rest.removeAll(b);
        return rest;
    }

    @Test
    void staticHandlesWorkWithoutAServer() {
        var misc = Internals.resolve().misc();
        assertNotNull(misc.handlerLists());
        assertNotNull(misc.serializationAliases());
    }

    @Test
    void internalsAreMadeOnce() {
        assertSame(Internals.resolve(), Internals.resolve());
    }
}
