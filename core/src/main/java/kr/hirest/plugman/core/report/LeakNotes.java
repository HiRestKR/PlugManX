package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.leak.LeakEntry;

import java.util.List;

/**
 * Turns what the leak tracker knows into what a report keeps. This is the only place where the report package
 * touches the leak package.
 */
public final class LeakNotes {
    private LeakNotes() {
    }

    /**
     * One note per entry, in the order given. The time is the entry's {@link LeakEntry#seconds()}.
     */
    public static List<LeakNote> of(List<LeakEntry> entries) {
        return entries.stream().map(LeakNotes::of).toList();
    }

    public static LeakNote of(LeakEntry entry) {
        var verdict = switch (entry.verdict()) {
            case COLLECTED -> LeakNote.Verdict.COLLECTED;
            case WAITING -> LeakNote.Verdict.WAITING;
            case SUSPECT -> LeakNote.Verdict.SUSPECT;
        };
        return new LeakNote(entry.plugin(), entry.version(), verdict, entry.seconds(), entry.holders());
    }
}
