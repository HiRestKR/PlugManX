package kr.hirest.plugman.paper.engine;

import java.util.List;

/** A check of PlugManX refuses the load, with a finished line and what it leaves behind. */
public final class LoadRefused extends Exception {
    private final transient List<String> residues;

    public LoadRefused(String message, List<String> residues) {
        super(message);
        this.residues = List.copyOf(residues);
    }

    List<String> residues() {
        return residues;
    }
}
