package com.conlangs.web;

import java.sql.Clob;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Thin JDBC helper: rows come back as maps with lower-case keys and CLOBs converted to strings. */
@Component
public class Db {
    private final JdbcTemplate jdbc;

    public Db(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Called with (sql, ms) for a query slower than {@link DebugLog#SLOW_QUERY_MS}; set by DebugLog. */
    static volatile java.util.function.BiConsumer<String, Long> slowQueryHook;
    private static final ThreadLocal<long[]> STATS = new ThreadLocal<>();      // {queries, nanos} of the request being timed
    private static final ThreadLocal<Boolean> REPORTING = new ThreadLocal<>();

    /** Starts counting this thread's queries (for the debug log of a request). */
    public static void startStats() {
        STATS.set(new long[2]);
    }

    /** Stops counting and returns {queries, milliseconds spent in the database}. */
    public static long[] endStats() {
        long[] s = STATS.get();
        STATS.remove();
        return s == null ? new long[] {0, 0} : new long[] {s[0], s[1] / 1_000_000};
    }

    private void timed(String sql, long t0) {
        long ns = System.nanoTime() - t0;
        long[] s = STATS.get();
        if (s != null) {
            s[0]++;
            s[1] += ns;
        }
        java.util.function.BiConsumer<String, Long> h = slowQueryHook;
        if (h != null && ns >= DebugLog.SLOW_QUERY_MS * 1_000_000L && REPORTING.get() == null && !sql.contains("app_log")) {
            REPORTING.set(true);
            try {
                h.accept(sql, ns / 1_000_000);
            } finally {
                REPORTING.remove();
            }
        }
    }

    public List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        long t0 = System.nanoTime();
        List<Map<String, Object>> fetched = jdbc.queryForList(sql, args);
        timed(sql, t0);
        for (Map<String, Object> raw : fetched) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : raw.entrySet()) {
                Object v = e.getValue();
                if (v instanceof Clob c) {
                    try {
                        v = c.getSubString(1, (int) c.length());
                    } catch (Exception ex) {
                        v = null;
                    }
                }
                m.put(e.getKey().toLowerCase(), v);
            }
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> r = rows(sql, args);
        return r.isEmpty() ? null : r.get(0);
    }

    public int update(String sql, Object... args) {
        long t0 = System.nanoTime();
        int n = jdbc.update(sql, args);
        timed(sql, t0);
        changed(sql);
        return n;
    }

    /**
     * Goes up with every change to the data (not with the admin log or connector usage, which no page shows), so
     * results worked out from the data (like the dictionaries in DictService) can be kept until it moves.
     */
    private final AtomicLong version = new AtomicLong();

    public long version() {
        return version.get();
    }

    /** Something changed the data without going through this class (e.g. Import everything). */
    public void changed() {
        version.incrementAndGet();
    }

    private void changed(String sql) {
        String q = sql.toLowerCase(Locale.ROOT);
        if (q.contains("app_log") || q.contains("app_settings") || q.contains("connector_keys") || q.contains("reset_codes") || q.contains("set last_login") || q.contains("notifications")) return;
        version.incrementAndGet();
        // in a transaction, others only see the change once it's committed: move the version again then, so nothing
        // worked out in between (from the data as it was) is kept
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) { version.incrementAndGet(); }
            });
        }
    }

    public long insert(String sql, Object... args) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, new String[] {"ID"});
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, kh);
        changed(sql);
        Number k = kh.getKey();
        return k == null ? -1 : k.longValue();
    }

    public long count(String sql, Object... args) {
        long t0 = System.nanoTime();
        Long n = jdbc.queryForObject(sql, Long.class, args);
        timed(sql, t0);
        return n == null ? 0 : n;
    }

    public static long num(Object o) {
        return ((Number) o).longValue();
    }
}
