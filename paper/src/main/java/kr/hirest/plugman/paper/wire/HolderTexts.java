package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.leak.HolderText;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * The texts of the leak probe, from the message catalogue: {@code HOLDER_<NAME>_WHERE} and {@code _DETAIL}, for a phrase
 * {@code HOLDER_<NAME>}. Without a fitting key the probe's own text is used. Any thread.
 */
final class HolderTexts implements HolderText.Texts {
    private final Function<Reason, String> catalogue;

    HolderTexts(Function<Reason, String> catalogue) {
        this.catalogue = Objects.requireNonNull(catalogue, "catalogue");
    }

    @Override
    public String text(HolderText text, boolean where, List<String> args) {
        var name = "HOLDER_" + text.name() + (text.fragment() ? "" : where ? "_WHERE" : "_DETAIL");
        MessageKey key;
        try {
            key = MessageKey.valueOf(name);
        } catch (IllegalArgumentException absent) {
            return null;
        }
        return key.argCount() == args.size() ? catalogue.apply(Reason.of(key, args.toArray())) : null;
    }
}
