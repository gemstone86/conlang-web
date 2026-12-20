package com.conlangs.web;

import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * The admin's debug switch. While it is on, requests, database use and the slow parts of working out a dictionary are
 * written to the admin log as DEBUG entries (category "perf" or "debug"). It switches itself off after a few hours so
 * it is not left on by mistake, and it survives a restart until then.
 */
@Component
public class DebugLog {
    public static final long HOURS = 4;
    private static final String KEY = "debug_until";
    /** A query slower than this is logged, with its SQL, while debugging is on. */
    public static final long SLOW_QUERY_MS = 150;
    private final Db db;
    private final AppLog applog;
    private volatile long until;

    public DebugLog(Db db, AppLog applog) {
        this.db = db;
        this.applog = applog;
        try {
            Map<String, Object> r = db.one("select v from server_flags where k=?", KEY);
            if (r != null) until = Long.parseLong(String.valueOf(r.get("v")));
        } catch (RuntimeException e) {
            until = 0;
        }
        Db.slowQueryHook = (sql, ms) -> {
            if (on()) applog.debug("debug", null, null, null, "Slow query: " + ms + " ms", sql);
        };
    }

    public boolean on() {
        long u = until;
        if (u == 0) return false;
        if (System.currentTimeMillis() > u) {
            set(false, null);
            return false;
        }
        return true;
    }

    public long untilMillis() {
        return on() ? until : 0;
    }

    public void set(boolean enable, Long uid) {
        until = enable ? System.currentTimeMillis() + HOURS * 3_600_000L : 0;
        try {
            db.update("delete from server_flags where k=?", KEY);
            if (enable) db.update("insert into server_flags(k, v) values (?,?)", KEY, String.valueOf(until));
        } catch (RuntimeException ignored) { /* the switch still works for this run */ }
        if (enable) applog.debug("debug", uid, null, null, "Debug logging on for " + HOURS + " hours", snapshot());
        else applog.info("debug", uid, "Debug logging off");
    }

    public void log(String category, Long uid, String request, Integer status, String message, String detail) {
        if (on()) applog.debug(category, uid, request, status, message, detail);
    }

    /** Where the server stands: memory, cores and how much data there is. */
    public String snapshot() {
        Runtime rt = Runtime.getRuntime();
        StringBuilder sb = new StringBuilder();
        sb.append("Java ").append(System.getProperty("java.version")).append(", ").append(rt.availableProcessors()).append(" cores, heap ")
          .append((rt.totalMemory() - rt.freeMemory()) >> 20).append(" of max ").append(rt.maxMemory() >> 20).append(" MB\n");
        try {
            sb.append("languages ").append(db.count("select count(*) from languages")).append(", words ").append(db.count("select count(*) from words"))
              .append(", forms stored ").append(db.count("select count(*) from word_forms")).append(", sound changes ").append(db.count("select count(*) from rules"))
              .append(", form rules ").append(db.count("select count(*) from form_rules")).append('\n');
            for (Map<String, Object> l : db.rows("select l.name, (select count(*) from words w where w.language_id=l.id) as words, (select count(*) from rules r where r.language_id=l.id) as rules from languages l order by words desc limit 12"))
                sb.append("  ").append(l.get("name")).append(": ").append(l.get("words")).append(" words, ").append(l.get("rules")).append(" sound changes\n");
        } catch (RuntimeException e) {
            sb.append("(counts not available: ").append(e.getMessage()).append(")");
        }
        return sb.toString();
    }

    public static String heap() {
        Runtime rt = Runtime.getRuntime();
        return ((rt.totalMemory() - rt.freeMemory()) >> 20) + "/" + (rt.maxMemory() >> 20) + " MB";
    }
}
