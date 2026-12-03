package kr.hirest.plugman.paper.data;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** A server whose reload does what the test says. {@link #registrarTree} is the tree new commands go to. */
final class FakeServer implements DataServer {
    record Registrar(Object context, boolean invalid) {
    }

    /** What a reload does. */
    interface Reload {
        CompletableFuture<Void> run(FakeServer server);
    }

    final List<String> log = new ArrayList<>();
    Object commands = new Object();
    Object registrarTree = commands;
    Object context = "old context";
    boolean invalid = true;
    Collection<String> selected = List.of("vanilla");
    RuntimeException discoverThrows;
    Error snapshotThrows;
    Error repairThrows;
    List<String> tail = List.of();
    Reload reload = FakeServer::succeed;
    /** What the wait does while the reload is not done; the last one is repeated. */
    final List<Runnable> waits = new ArrayList<>();
    int awaited;

    CompletableFuture<Void> succeed() {
        commands = new Object();
        registrarTree = commands;
        context = "new context";
        invalid = true;
        return CompletableFuture.completedFuture(null);
    }

    /** The new tree was made and then something threw, before the new data was in place. */
    CompletableFuture<Void> failEarly(Throwable thrown) {
        registrarTree = new Object();
        context = "new context";
        invalid = false;
        return CompletableFuture.failedFuture(new java.util.concurrent.CompletionException(thrown));
    }

    /** The new data is in place, then a plugin's command handler threw. */
    CompletableFuture<Void> failLate(Throwable thrown) {
        succeed();
        invalid = false;
        return CompletableFuture.failedFuture(thrown);
    }

    @Override
    public Object commands() {
        return commands;
    }

    @Override
    public boolean registrarUsesLiveCommands() {
        return registrarTree == commands;
    }

    @Override
    public Object registrar() {
        if (snapshotThrows != null) throw snapshotThrows;
        return new Registrar(context, invalid);
    }

    @Override
    public void repair(Object registrar) {
        if (repairThrows != null) throw repairThrows;
        log.add("repair");
        registrarTree = commands;
        context = ((Registrar) registrar).context();
        validity(registrar);
    }

    @Override
    public void validity(Object registrar) {
        invalid = ((Registrar) registrar).invalid();
    }

    @Override
    public Collection<String> selected() {
        return selected;
    }

    @Override
    public List<String> discover() {
        log.add("discover");
        if (discoverThrows != null) throw discoverThrows;
        selected = List.of("vanilla", "Plugin/new");
        return List.copyOf(selected);
    }

    @Override
    public void select(Collection<String> packs) {
        selected = packs;
    }

    @Override
    public CompletableFuture<Void> reload(Collection<String> packs) {
        log.add("reload " + packs);
        return reload.run(this);
    }

    @Override
    public void await(CompletableFuture<?> reload) {
        if (!waits.isEmpty()) waits.get(Math.min(awaited++, waits.size() - 1)).run();
    }

    @Override
    public List<String> finishFailedTail() {
        log.add("tail on " + (registrarTree == commands ? "live" : "dead"));
        return tail;
    }
}
