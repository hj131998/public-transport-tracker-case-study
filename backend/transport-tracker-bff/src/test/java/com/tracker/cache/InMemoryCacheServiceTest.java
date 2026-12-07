package com.tracker.cache;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryCacheServiceTest {

    @Test
    void putThenGet_returnsValueWhileFresh() {
        InMemoryCacheService cache = new InMemoryCacheService(30, 300, 100);
        cache.put("k", "v");

        assertThat(cache.get("k", String.class)).contains("v");
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void get_missReturnsEmpty() {
        InMemoryCacheService cache = new InMemoryCacheService(30, 300, 100);
        assertThat(cache.get("missing", String.class)).isEmpty();
    }

    @Test
    void get_expiredEntryReturnsEmpty() {
        // ttl=0 => any entry is immediately expired for get()
        InMemoryCacheService cache = new InMemoryCacheService(0, 300, 100);
        cache.put("k", "v");

        assertThat(cache.get("k", String.class)).isEmpty();
    }

    @Test
    void getStale_servesEntryWithinStaleTtl() {
        // fresh ttl=0 (expired for get), stale ttl large (still valid for getStale)
        InMemoryCacheService cache = new InMemoryCacheService(0, 300, 100);
        cache.put("k", "v");

        assertThat(cache.get("k", String.class)).isEmpty();
        assertThat(cache.getStale("k", String.class)).contains("v");
    }

    @Test
    void getStale_missReturnsEmpty() {
        InMemoryCacheService cache = new InMemoryCacheService(30, 300, 100);
        assertThat(cache.getStale("missing", String.class)).isEmpty();
    }

    @Test
    void getStale_expiredBeyondStaleTtlReturnsEmpty() {
        InMemoryCacheService cache = new InMemoryCacheService(0, 0, 100);
        cache.put("k", "v");

        assertThat(cache.getStale("k", String.class)).isEmpty();
    }

    @Test
    void evict_removesEntry() {
        InMemoryCacheService cache = new InMemoryCacheService(30, 300, 100);
        cache.put("k", "v");
        cache.evict("k");

        assertThat(cache.get("k", String.class)).isEmpty();
        assertThat(cache.size()).isZero();
    }

    @Test
    void lruEviction_dropsEldestWhenOverCapacity() {
        InMemoryCacheService cache = new InMemoryCacheService(30, 300, 2);
        cache.put("a", "1");
        cache.put("b", "2");
        cache.put("c", "3"); // exceeds maxSize=2, eldest (a) evicted

        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.get("a", String.class)).isEmpty();
        assertThat(cache.get("c", String.class)).contains("3");
    }

    @Test
    void evictExpired_removesStaleEntries() {
        InMemoryCacheService cache = new InMemoryCacheService(0, 0, 100);
        cache.put("k", "v");

        cache.evictExpired();

        assertThat(cache.size()).isZero();
    }

    @Test
    void evictExpired_keepsFreshEntries() {
        InMemoryCacheService cache = new InMemoryCacheService(30, 300, 100);
        cache.put("k", "v");

        cache.evictExpired();

        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void get_castsToRequestedType() {
        InMemoryCacheService cache = new InMemoryCacheService(30, 300, 100);
        cache.put("num", 42);

        Optional<Integer> value = cache.get("num", Integer.class);
        assertThat(value).contains(42);
    }
}
