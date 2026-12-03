package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.StateTypes;
import kr.hirest.plugman.core.testkit.FakeStateTypes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A vault with one member, {@link #PLUG}, and the reasons that it logs.
 */
final class StateFixture {
    static final PluginId PLUG = new PluginId("Plug");
    static final String OP = "op-1";

    final List<Reason> logged = new ArrayList<>();
    final MemoryStateVault vault;

    StateFixture() {
        this(new FakeStateTypes());
    }

    StateFixture(StateTypes types) {
        vault = new MemoryStateVault(new StateCodec(types), logged::add);
    }

    StateVault.Writer open() {
        vault.open(OP, Map.of(PLUG, "1.0"));
        return vault.writer(PLUG);
    }

    StateVault.Reader seal() {
        vault.seal();
        return vault.reader(PLUG).orElseThrow();
    }

    Object roundTrip(Object value) {
        open().put("k", value);
        return seal().get("k").orElseThrow();
    }
}
