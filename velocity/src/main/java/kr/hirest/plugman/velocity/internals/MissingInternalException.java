package kr.hirest.plugman.velocity.internals;

/**
 * A proxy internal is absent or not accessible. The message names {@code class#member}. Thrown while resolving the
 * handles of {@link VelocityInternals} and when an optional internal that is absent is used.
 */
public final class MissingInternalException extends RuntimeException {
    private final String member;

    public MissingInternalException(String member, Throwable cause) {
        super(member + (cause == null ? "" : ": " + cause), cause);
        this.member = member;
    }

    public MissingInternalException(String member) {
        this(member, null);
    }

    /** {@code class#member} of the internal. */
    public String member() {
        return member;
    }
}
