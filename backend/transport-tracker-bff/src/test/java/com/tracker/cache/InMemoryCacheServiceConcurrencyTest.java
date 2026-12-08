package com.tracker.cache;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression test for a data race: the store is an access-ordered LinkedHashMap, so every get()
 * moves the entry to the tail of its internal linked list (a structural modification). Reads
 * therefore must not run concurrently with each other.
 *
 * The test hammers get() from several threads, then walks the linked list and checks it still
 * holds exactly the entries the map thinks it has, each once, with no cycle.
 */
class InMemoryCacheServiceConcurrencyTest {

    private static final int KEYS = 64;
    private static final int THREADS = 8;
    private static final int READS_PER_THREAD = 200_000;

    private ch.qos.logback.classic.Level previousLevel;

    /** 1.6 M reads would print 1.6 M DEBUG "Cache HIT" lines (com.tracker logs at DEBUG); silence just this logger. */
    @org.junit.jupiter.api.BeforeEach
    void quietCacheLogger() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(InMemoryCacheService.class);
        previousLevel = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.WARN);
    }

    @org.junit.jupiter.api.AfterEach
    void restoreCacheLogger() {
        ((ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(InMemoryCacheService.class))
                .setLevel(previousLevel);
    }

    @Test
    void concurrentReads_keepTheLruListIntact() throws Exception {
        InMemoryCacheService cache = new InMemoryCacheService(300, 600, KEYS);
        for (int i = 0; i < KEYS; i++) cache.put("k" + i, "v" + i);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        for (int t = 0; t < THREADS; t++) {
            pool.submit(() -> {
                try {
                    start.await();
                    ThreadLocalRandom random = ThreadLocalRandom.current();
                    for (int i = 0; i < READS_PER_THREAD; i++) {
                        String key = "k" + random.nextInt(KEYS);
                        if (i % 2 == 0) cache.get(key, String.class);
                        else cache.getStale(key, String.class);
                    }
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).as("readers finished").isTrue();

        assertThat(failure.get()).as("no reader threw").isNull();
        assertLinkedListIntact(cache);
        // Every key must still be readable
        for (int i = 0; i < KEYS; i++) {
            assertThat(cache.get("k" + i, String.class)).as("k" + i).contains("v" + i);
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertLinkedListIntact(InMemoryCacheService cache) {
        Map<String, ?> store = (Map<String, ?>) ReflectionTestUtils.getField(cache, "store");
        int expected = store.size();

        // Iterating a LinkedHashMap follows the internal before/after links, not the hash table
        Set<String> seen = new HashSet<>();
        int walked = 0;
        Iterator<String> it = store.keySet().iterator();
        while (it.hasNext() && walked <= expected * 2) {   // cap: a corrupted list can contain a cycle
            seen.add(it.next());
            walked++;
        }
        assertThat(walked).as("linked-list length vs map size").isEqualTo(expected);
        assertThat(seen).as("each entry exactly once").hasSize(expected);
        assertThat(expected).isEqualTo(KEYS);
    }
}
