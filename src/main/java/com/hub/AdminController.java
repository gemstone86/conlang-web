package com.hub;

import com.conlangs.web.AdminMode;
import com.conlangs.web.Auth;
import com.conlangs.web.Db;
import jakarta.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The admin dashboard (/admin/): every account, with what it has in Root and Rune and the weather generator. Admins only. */
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private final Auth auth;
    private final Db db;
    private final List<String> weatherAdmins;
    private final AdminMode adminMode;

    public AdminController(Auth auth, Db db, AdminMode adminMode, @Value("${EON_ADMINS:" + com.eonweather.core.Api.DEFAULT_ADMINS + "}") String eonAdmins) {
        this.adminMode = adminMode;
        this.auth = auth;
        this.db = db;
        this.weatherAdmins = Arrays.stream(eonAdmins.split(",")).map(String::trim).filter(a -> !a.isEmpty()).toList();
    }

    /** {users: [...], totals: {...}, registrationOpen}: one row per account (not the built-in weather account). */
    @GetMapping("/users")
    public Map<String, Object> users(HttpSession s) {
        auth.requireAdmin(s);
        List<Map<String, Object>> users = db.rows("select u.id, u.username, u.is_admin, u.created, u.last_login, "
                + "(select count(*) from worlds w where w.owner_id=u.id) as worlds, "
                + "(select count(*) from languages l where l.owner_id=u.id) as languages, "
                + "(select count(*) from words x join languages l on l.id=x.language_id where l.owner_id=u.id) as words, "
                + "(select count(*) from shares sh where sh.user_id=u.id) as shared_with, "
                + "(select count(*) from campaigns c where c.owner_id=u.id) as campaigns, "
                + "(select count(*) from maps m where m.owner_id=u.id and m.deleted_at is null) as maps, "
                + "(select count(*) from notes n where n.owner_id=u.id) as notes, "
                + "(select count(*) from connector_keys k where k.user_id=u.id) as connector_keys "
                + "from users u where " + Auth.REAL_USER + " order by lower(u.username)");
        Map<String, Long> totals = new LinkedHashMap<>();
        for (String k : List.of("worlds", "languages", "words", "campaigns", "maps", "notes")) totals.put(k, 0L);
        long admins = 0;
        for (Map<String, Object> u : users) {
            boolean site = Boolean.TRUE.equals(u.get("is_admin"));
            boolean weather = site || weatherAdmins.stream().anyMatch(a -> a.equalsIgnoreCase((String) u.get("username")));
            u.put("weather_admin", weather);
            if (site) admins++;
            for (String k : totals.keySet()) totals.merge(k, Db.num(u.get(k)), Long::sum);
        }
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("users", (long) users.size());
        t.put("admins", admins);
        t.putAll(totals);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("users", new ArrayList<>(users));
        out.put("totals", t);
        out.put("registrationOpen", auth.registrationOpen());
        return out;
    }

    /**
     * {days: [{day, all: {uniques, views}, home: {...}, rune: {...}, weather: {...}}], total: {uniques, views}}: the
     * visitors the pages had the last `days` days (default 30), newest first (see VisitFilter). Admins only.
     */
    @GetMapping("/visits")
    public Map<String, Object> visits(HttpSession s, @org.springframework.web.bind.annotation.RequestParam(defaultValue = "30") int days) {
        auth.requireAdmin(s);
        int n = Math.max(1, Math.min(days, 800));
        List<Map<String, Object>> rows = db.rows("select visit_day, area, uniques, views from visit_stats where visit_day > ? order by visit_day desc",
                java.sql.Date.valueOf(java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(n)));
        Map<String, Map<String, Object>> byDay = new LinkedHashMap<>();
        long uniques = 0, views = 0;
        for (Map<String, Object> r : rows) {
            String day = String.valueOf(r.get("visit_day")).substring(0, 10), area = (String) r.get("area");
            Map<String, Object> d = byDay.computeIfAbsent(day, k -> { Map<String, Object> m = new LinkedHashMap<>(); m.put("day", k); return m; });
            d.put(area, Map.of("uniques", Db.num(r.get("uniques")), "views", Db.num(r.get("views"))));
            if (area.equals("all")) { uniques += Db.num(r.get("uniques")); views += Db.num(r.get("views")); }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", new ArrayList<>(byDay.values()));
        out.put("total", Map.of("uniques", uniques, "views", views));
        return out;
    }

    /** Every Root and Rune language on the site, whoever made it: for the admin to see who has created what. */
    @GetMapping("/languages")
    public Map<String, Object> languages(HttpSession s) {
        auth.requireAdmin(s);
        List<Map<String, Object>> rows = db.rows("select l.id, l.name, l.world_id, w.name as world_name, u.username as owner, wu.username as world_owner, l.is_public, "
                + "(select count(*) from words x where x.language_id=l.id) as words, (select count(*) from rules r where r.language_id=l.id) as rules, "
                + "(select max(e.created) from edit_log e where e.language_id=l.id) as last_edit "
                + "from languages l join worlds w on w.id=l.world_id left join users u on u.id=l.owner_id left join users wu on wu.id=w.owner_id "
                + "order by lower(w.name), lower(l.name)");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("languages", rows);
        return out;
    }

    /** {full, until, hours}: whether this admin currently has full access to other people's languages (otherwise read-only). */
    @GetMapping("/edit-mode")
    public Map<String, Object> editMode(HttpSession s) {
        long uid = auth.requireAdmin(s);
        return Map.of("full", adminMode.full(uid), "until", adminMode.until(uid), "hours", AdminMode.HOURS);
    }

    @org.springframework.web.bind.annotation.PostMapping("/edit-mode")
    public Map<String, Object> setEditMode(@org.springframework.web.bind.annotation.RequestBody Map<String, Object> b, HttpSession s) {
        long uid = auth.requireAdmin(s);
        adminMode.set(uid, Boolean.TRUE.equals(b.get("full")));
        return Map.of("full", adminMode.full(uid), "until", adminMode.until(uid), "hours", AdminMode.HOURS);
    }
}
