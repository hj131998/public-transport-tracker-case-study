package com.tracker.cache;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CacheEntryTest {

    @Test
    void freshEntry_isNotExpiredAgainstPositiveTtl() {
        CacheEntry<String> entry = new CacheEntry<>("value");

        assertThat(entry.getData()).isEqualTo("value");
        assertThat(entry.getCreatedAt()).isNotNull();
        assertThat(entry.isExpired(30)).isFalse();
        assertThat(entry.ageSeconds()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void zeroTtl_isAlwaysExpired() {
        // isExpired uses >= so age (0) >= ttl (0) is true immediately
        CacheEntry<String> entry = new CacheEntry<>("value");
        assertThat(entry.isExpired(0)).isTrue();
    }
}
