package kr.hirest.plugman.velocity.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PlainCauseTest {
    private static final String ISE = "java.lang.IllegalStateException";

    @Test
    void aSingleFailureIsOneLine() {
        assertEquals(ISE + ": fails as asked", PlainCause.text(new IllegalStateException("fails as asked")));
        assertEquals(ISE, PlainCause.text(new IllegalStateException()));
    }

    @Test
    void aWrapperMadeFromItsCauseAloneShowsTheCauseOnce() {
        var thrown = new IllegalStateException(new IllegalStateException("tp-fail-enable fails as asked"));
        assertEquals(ISE + ": tp-fail-enable fails as asked", PlainCause.text(thrown));
        assertEquals(ISE + ": tp-fail-enable fails as asked", PlainCause.text(PlainCause.of(thrown)));
    }

    @Test
    void aWrapperOfAnotherTypeIsLeftOutToo() {
        var thrown = new RuntimeException(new IllegalStateException("boom"));
        assertEquals(ISE + ": boom", PlainCause.text(thrown));
    }

    @Test
    void theFailureBelowAWrapperKeepsItsOwnCause() {
        var missing = new NoClassDefFoundError("a/Missing");
        missing.initCause(new ClassNotFoundException("a.Missing"));
        assertEquals("java.lang.NoClassDefFoundError: a/Missing / java.lang.ClassNotFoundException: a.Missing", PlainCause.text(new Error(missing)));
    }

    @Test
    void aMessageThatEndsWithItsCauseKeepsItsBeginning() {
        var cause = new IllegalArgumentException("bad");
        assertEquals(ISE + ": cannot start: java.lang.IllegalArgumentException: bad", PlainCause.text(new IllegalStateException("cannot start: " + cause, cause)));
    }

    @Test
    void ownMessageAndCauseStayTogether() {
        var thrown = new IllegalStateException("outer text", new IllegalArgumentException("inner text"));
        var expected = ISE + ": outer text / java.lang.IllegalArgumentException: inner text";
        assertEquals(expected, PlainCause.text(thrown));
        assertEquals(expected, PlainCause.text(PlainCause.of(thrown)));
    }

    @Test
    void threeLevelsShowTheOutermostAndTheRoot() {
        var thrown = new IllegalStateException("one", new RuntimeException("two", new IllegalArgumentException("three")));
        assertEquals(ISE + ": one / java.lang.IllegalArgumentException: three", PlainCause.text(thrown));
    }

    @Test
    void threeLevelsWithTwoWrappersCollapse() {
        var thrown = new IllegalStateException(new IllegalStateException(new IllegalStateException("root")));
        assertEquals(ISE + ": root", PlainCause.text(thrown));
    }

    @Test
    void anOuterLineThatEndsWithTheRootLineIsNotRepeated() {
        var root = new IllegalArgumentException("inner text");
        var thrown = new RuntimeException("while loading, " + "java.lang.IllegalArgumentException: inner text", root);
        assertEquals(
                "java.lang.RuntimeException: while loading, java.lang.IllegalArgumentException: inner text",
                PlainCause.text(thrown));
    }

    @Test
    void nullMessagesShowOnlyTheClassName() {
        var thrown = new IllegalStateException((String) null, new IllegalArgumentException((String) null));
        assertEquals(ISE + " / java.lang.IllegalArgumentException", PlainCause.text(thrown));
    }

    @Test
    void aMessageThatThrowsDoesNotBreakTheText() {
        var thrown = new IllegalStateException("outer text", new RuntimeException() {
            @Override
            public String getMessage() {
                throw new IllegalStateException("no message");
            }
        });
        var text = PlainCause.text(thrown);
        assertEquals(ISE + ": outer text / " + thrown.getCause().getClass().getName() + " (its message could not be read)", text);
    }
}
