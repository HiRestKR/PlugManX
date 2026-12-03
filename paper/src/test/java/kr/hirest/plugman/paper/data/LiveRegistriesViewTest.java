package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.paper.registry.VanillaServer;
import net.minecraft.core.HolderLookup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(120)
class LiveRegistriesViewTest {
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final LiveRegistriesView view = new LiveRegistriesView(() -> List.of(VanillaServer.get().access()), lock.readLock());

    @Test
    void knowsEntriesOfDataDrivenAndStaticRegistriesByIdOrPath() {
        assertTrue(view.has("enchantment", "minecraft:sharpness"));
        assertTrue(view.has("minecraft:enchantment", "sharpness"));
        assertTrue(view.has("worldgen/biome", "minecraft:plains"));
        assertTrue(view.has("minecraft:item", "minecraft:stone"));
    }

    @Test
    void whatIsNotThereOrNoValidNameIsFalse() {
        assertFalse(view.has("enchantment", "tptest:none"));
        assertFalse(view.has("nothing", "minecraft:sharpness"));
        assertFalse(view.has("Not Valid", "minecraft:sharpness"));
        assertFalse(view.has("enchantment", "Not Valid"));
        assertFalse(view.has("", ""));
    }

    @Test
    void everyProviderIsAsked() {
        HolderLookup.Provider empty = HolderLookup.Provider.create(Stream.empty());
        assertTrue(new LiveRegistriesView(() -> List.of(empty, VanillaServer.get().access()), lock.readLock()).has("enchantment", "sharpness"));
    }

    @Test
    void aReaderOnAnotherThreadWaitsForAWrite() {
        VanillaServer.get();
        lock.writeLock().lock();
        CompletableFuture<Boolean> reader;
        try {
            reader = CompletableFuture.supplyAsync(() -> view.has("enchantment", "sharpness"));
            assertThrows(TimeoutException.class, () -> reader.get(200, TimeUnit.MILLISECONDS));
        } finally {
            lock.writeLock().unlock();
        }
        assertTrue(reader.join());
    }
}
