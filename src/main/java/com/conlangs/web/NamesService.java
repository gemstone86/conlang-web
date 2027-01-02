package com.conlangs.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** The Names tab: a naming culture per language (how names work, name patterns) and the language's list of names. */
@Service
public class NamesService {
    static final Set<String> KINDS = Set.of("given", "family", "epithet", "place", "title", "other");
    static final Set<String> GENDERS = Set.of("any", "masculine", "feminine", "neutral");

    private final Db db;
    private final Access access;
    private final AppLog applog;
    private final DictService dict;

    public NamesService(Db db, Access access, AppLog applog, DictService dict) {
        this.db = db;
        this.access = access;
        this.applog = applog;
        this.dict = dict;
    }

    private static String clean(String s, int max) {
        if (s == null) return null;
        String t = s.strip();
        if (t.isEmpty()) return null;
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static String kind(String k) {
        String t = k == null ? "given" : k.strip().toLowerCase();
        if (t.isEmpty()) t = "given";
        if (!KINDS.contains(t)) throw new ApiException(400, "The kind of name must be one of: " + String.join(", ", new java.util.TreeSet<>(KINDS)) + ".");
        return t;
    }

    private static String gender(String g) {
        String t = g == null ? "any" : g.strip().toLowerCase();
        if (t.isEmpty()) t = "any";
        if (!GENDERS.contains(t)) throw new ApiException(400, "The gender must be one of: any, masculine, feminine, neutral.");
        return t;
    }

    /** The culture and every name of a language. */
    public Map<String, Object> get(long uid, long langId, Integer year) {
        access.need(uid, langId, Access.VIEWER);
        Map<String, Object> c = db.one("select description, patterns, notes from naming_cultures where language_id=?", langId);
        Map<String, Object> culture = new LinkedHashMap<>();
        culture.put("description", c == null || c.get("description") == null ? "" : c.get("description"));
        culture.put("patterns", c == null || c.get("patterns") == null ? "" : c.get("patterns"));
        culture.put("notes", c == null || c.get("notes") == null ? "" : c.get("notes"));
        List<Map<String, Object>> names = db.rows("select id, name, kind, gender, meaning, notes, frozen, year from names where language_id=? order by kind, lower(name)", langId);
        if (year != null) {   // what each name looks like in that year: frozen names never change, the others follow the sound changes
            List<String> forms = new ArrayList<>();
            List<Integer> starts = new ArrayList<>();
            for (Map<String, Object> n : names) { forms.add((String) n.get("name")); starts.add(((Number) n.get("year")).intValue()); }
            List<String> shown = dict.evolveInLanguage(langId, forms, starts, year);
            for (int i = 0; i < names.size(); i++) {
                Map<String, Object> n = names.get(i);
                boolean frozen = Boolean.TRUE.equals(n.get("frozen"));
                n.put("shown", frozen ? n.get("name") : shown.get(i));
                n.put("exists", year >= ((Number) n.get("year")).intValue());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("culture", culture);
        out.put("names", names);
        return out;
    }

    public void saveCulture(long uid, long langId, String description, String patterns, String notes) {
        access.need(uid, langId, Access.EDITOR);
        String d = clean(description, 8000), p = clean(patterns, 2000), n = clean(notes, 4000);
        if (db.update("update naming_cultures set description=?, patterns=?, notes=? where language_id=?", d, p, n, langId) == 0)
            db.update("insert into naming_cultures(language_id, description, patterns, notes) values (?,?,?,?)", langId, d, p, n);
        applog.info("edit", uid, "Edited the naming culture of language #" + langId);
    }

    public long add(long uid, long langId, String name, String kind, String gender, String meaning, String notes, Boolean frozen, Integer year) {
        access.need(uid, langId, Access.EDITOR);
        String nm = clean(name, 200);
        if (nm == null) throw new ApiException(400, "Write the name.");
        String k = kind(kind), g = gender(gender);
        if (db.count("select count(*) from names where language_id=? and lower(name)=lower(?) and kind=?", langId, nm, k) > 0)
            throw new ApiException(409, "'" + nm + "' is on the list already as a " + k + " name.");
        long id = db.insert("insert into names(language_id, name, kind, gender, meaning, notes, frozen, year, created_by) values (?,?,?,?,?,?,?,?,?)",
                langId, nm, k, g, clean(meaning, 400), clean(notes, 2000), frozen == null || frozen, year == null ? 0 : year, uid);
        applog.info("edit", uid, "Added the name '" + nm + "' to language #" + langId);
        return id;
    }

    /** One name per line: "name; kind; gender; meaning" (a tab works too). Only the name is required. */
    public Map<String, Object> bulk(long uid, long langId, String text) {
        access.need(uid, langId, Access.EDITOR);
        List<String> added = new ArrayList<>(), onList = new ArrayList<>(), bad = new ArrayList<>();
        for (String line : (text == null ? "" : text).split("\\R")) {
            if (line.isBlank()) continue;
            String[] f = line.split("[;\\t]", 4);
            String nm = clean(f[0], 200);
            try {
                if (nm == null) throw new ApiException(400, "empty");
                String k = kind(f.length > 1 ? f[1] : null), g = gender(f.length > 2 ? f[2] : null);
                if (db.count("select count(*) from names where language_id=? and lower(name)=lower(?) and kind=?", langId, nm, k) > 0) { onList.add(nm); continue; }
                db.insert("insert into names(language_id, name, kind, gender, meaning, created_by) values (?,?,?,?,?,?)",
                        langId, nm, k, g, f.length > 3 ? clean(f[3], 400) : null, uid);
                added.add(nm);
            } catch (ApiException e) {
                bad.add(line.strip());
            }
        }
        if (!added.isEmpty()) applog.info("edit", uid, "Added " + added.size() + " names to language #" + langId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", added);
        out.put("onList", onList);
        out.put("bad", bad);
        return out;
    }

    public void update(long uid, long id, String name, String kind, String gender, String meaning, String notes, Boolean frozen, Integer year) {
        Map<String, Object> m = db.one("select language_id from names where id=?", id);
        if (m == null) throw new ApiException(404, "That name doesn't exist.");
        access.need(uid, Db.num(m.get("language_id")), Access.EDITOR);
        String nm = clean(name, 200);
        if (nm == null) throw new ApiException(400, "Write the name.");
        db.update("update names set name=?, kind=?, gender=?, meaning=?, notes=?, frozen=?, year=? where id=?", nm, kind(kind), gender(gender), clean(meaning, 400), clean(notes, 2000),
                frozen == null || frozen, year == null ? 0 : year, id);
    }

    public void delete(long uid, long id) {
        Map<String, Object> m = db.one("select language_id, name from names where id=?", id);
        if (m == null) throw new ApiException(404, "That name doesn't exist.");
        long langId = Db.num(m.get("language_id"));
        access.need(uid, langId, Access.EDITOR);
        db.update("delete from names where id=?", id);
        applog.info("edit", uid, "Removed the name '" + m.get("name") + "' from language #" + langId);
    }
}
