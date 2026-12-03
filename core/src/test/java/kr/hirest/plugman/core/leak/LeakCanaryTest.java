package kr.hirest.plugman.core.leak;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeakCanaryTest {
    private static final Duration WAIT = Duration.ofSeconds(30);

    @Test
    void theCanaryPoolIsFilledAtStartAndRefilledAfterEveryRelease() {
        try (var canaries = new LeakCanary()) {
            assertEquals(LeakCanary.POOL, canaries.pooled());
            assertEquals(2, canaries.release(2).size());
            assertEquals(LeakCanary.POOL, canaries.pooled());
            assertEquals(LeakCanary.POOL, canaries.release(10).size());
            assertEquals(LeakCanary.POOL, canaries.pooled());
        }
    }

    @Test
    void everyCanaryIsALoaderThatDefinedAClassOfItsOwn() throws ClassNotFoundException {
        try (var canaries = new LeakCanary()) {
            var refs = canaries.release(2);
            var first = refs.get(0).get();
            var second = refs.get(1).get();
            assertNotSame(first, second);
            for (var loader : List.of(first, second)) {
                assertNotNull(loader.getDefinedPackage("plugman.canary"), "no class was defined by " + loader);
                var type = loader.loadClass(LeakCanary.CLASS_NAME);
                assertSame(loader, type.getClassLoader());
            }
            assertNotSame(first.loadClass(LeakCanary.CLASS_NAME), second.loadClass(LeakCanary.CLASS_NAME));
        }
    }

    @Test
    void aReleasedCanaryIsFreedByARealCollectionSoThePoolKeepsNothingOfIt() throws InterruptedException {
        try (var canaries = new LeakCanary()) {
            var refs = canaries.release(LeakCanary.POOL);
            assertTrue(GcSupport.awaitCleared(WAIT, refs), "a released canary is still reachable");
        }
    }

    @Test
    void closeDropsThePoolAndLaterReleasesGiveNothing() {
        var canaries = new LeakCanary();
        canaries.close();
        assertEquals(0, canaries.pooled());
        assertEquals(List.of(), canaries.release(2));
        canaries.close();
    }
}
