package com.conlangs.web;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Keeps the result of slow read-only work until anything in the data changes ({@link Db#version()}): the most recently
 * used few are kept. Values are handed out as they are, so callers must only read them.
 */
final class VersionCache<V> {
    private record Kept<V>(long version, V value) {}

    private final Db db;
    private final Map<String, Kept<V>> kept;

    VersionCache(Db db, int size) {
        this.db = db;
        this.kept = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Kept<V>> eldest) {
                return size() > size;
            }
        });
    }

    V get(String key, Supplier<V> work) {
        long version = db.version();   // from before the work: if the data changes meanwhile, it is worked out again next time
        Kept<V> k = kept.get(key);
        if (k != null && k.version() == version) return k.value();
        V v = work.get();
        kept.put(key, new Kept<>(version, v));
        return v;
    }
}
