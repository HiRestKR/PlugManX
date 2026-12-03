package kr.hirest.plugman.paper.check;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemberParseTest {
    @Test
    void readsEveryKind() {
        var field = Member.parse("field priv static a.B c D", true);
        assertEquals(new Member(Member.Kind.FIELD, true, true, true, "a.B", "c", null, "D"), field);
        assertEquals("a.B#c", field.key());

        var method = Member.parse("method pub a.B$C run (X,Y) Z", false);
        assertEquals(new Member(Member.Kind.METHOD, false, false, false, "a.B$C", "run", "(X,Y)", "Z"), method);

        var any = Member.parse("method pub a.B run (*)", true);
        assertEquals(Member.ANY, any.params());
        assertNull(any.type());

        var ctor = Member.parse("ctor pub a.B ()", true);
        assertEquals("a.B#<init>", ctor.key());
        assertEquals("()", ctor.params());

        assertEquals("a.B", Member.parse("class a.B", true).key());
    }

    @Test
    void refusesLinesThatAreNotOfThatShape() {
        for (var bad : new String[] {"", "thing a.B", "field private a.B c D", "field pub a.B c", "field pub a.B c D E",
            "method pub a.B run X Y", "method pub a.B run (X)", "ctor pub a.B", "class"}) {
            var e = assertThrows(IllegalArgumentException.class, () -> Member.parse(bad, true), bad);
            assertTrue(e.getMessage().contains("cannot read internals line"), e.getMessage());
        }
    }

    @Test
    void listNeedsASectionFirstAndIgnoresComments() {
        assertThrows(IllegalArgumentException.class, () -> MemberList.parse("class a.B"));
        var list = MemberList.parse("""
            # comment

            @optional
            class a.B
            @required
            class a.C
            """);
        assertEquals(2, list.size());
        assertFalse(list.get(0).required());
        assertTrue(list.get(1).required());
    }
}
