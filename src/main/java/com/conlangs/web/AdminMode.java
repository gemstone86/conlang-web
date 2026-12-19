package com.conlangs.web;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * What a site admin may do in other people's languages. By default an admin can read every language (to see who has
 * made what) but not change it. The admin can give themselves full access for a couple of hours; it ends by itself and
 * is forgotten when the server restarts.
 */
@Component
public class AdminMode {
    public static final long HOURS = 2;
    private final Db db;
    private final Map<Long, Long> fullUntil = new ConcurrentHashMap<>();
    private final Map<Long, long[]> adminCache = new ConcurrentHashMap<>();   // uid -> {is admin (0/1), checked at ms}
    private final AppLog applog;

    public AdminMode(Db db, AppLog applog) {
        this.db = db;
        this.applog = applog;
    }

    public boolean isAdmin(long uid) {
        if (uid <= 0) return false;
        long now = System.currentTimeMillis();
        long[] c = adminCache.get(uid);
        if (c != null && now - c[1] < 30_000) return c[0] == 1;
        Map<String, Object> u = db.one("select is_admin from users where id=?", uid);
        boolean admin = u != null && Boolean.TRUE.equals(u.get("is_admin"));
        adminCache.put(uid, new long[] {admin ? 1 : 0, now});
        return admin;
    }

    public boolean full(long uid) {
        Long u = fullUntil.get(uid);
        if (u == null) return false;
        if (System.currentTimeMillis() > u) {
            fullUntil.remove(uid);
            return false;
        }
        return isAdmin(uid);
    }

    public long until(long uid) {
        return full(uid) ? fullUntil.get(uid) : 0;
    }

    public void set(long uid, boolean on) {
        if (on) fullUntil.put(uid, System.currentTimeMillis() + HOURS * 3_600_000L);
        else fullUntil.remove(uid);
        applog.info("system", uid, on ? "Admin gave themselves full access to all languages for " + HOURS + " hours" : "Admin went back to read-only access to other people's languages");
    }
}
