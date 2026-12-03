package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;

import java.util.Optional;

/**
 * Knows one server type, {@link Place}, and one server enum, {@link Weather}.
 */
public final class FakeStateTypes implements StateTypes {
    public record Place(String world, int x) {
    }

    public enum Weather {
        CLEAR, RAIN
    }

    private record Numbers(String world, int x) {
    }

    @Override
    public boolean isServerClass(Class<?> c) {
        return c == Place.class || c == Weather.class;
    }

    @Override
    public Optional<Encoded> encode(Object o) {
        return o instanceof Place(var world, var x) ? Optional.of(new Encoded("place", new Numbers(world, x))) : Optional.empty();
    }

    @Override
    public Object decode(Encoded e) {
        if (e.type().equals("place") && e.payload() instanceof Numbers(var world, var x)) return new Place(world, x);
        throw new IllegalArgumentException("unknown type " + e.type());
    }
}
