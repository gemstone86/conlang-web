package com.conlangs.web;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Builds interlinear sentences from parenthesis input, using each word's form in the language at a given year. */
@Service
public class SentenceService {
    private static final Pattern ID = Pattern.compile("#(\\d+)\\s*$");

    private final Db db;
    private final Access access;
    private final EvolverFactory evolvers;

    public SentenceService(Db db, Access access, EvolverFactory evolvers) {
        this.db = db;
        this.access = access;
        this.evolvers = evolvers;
        this.listed = new VersionCache<>(db, 12);
    }

    private final VersionCache<List<Map<String, Object>>> listed;

    /** The saved sentences with their built form; worked out once until the data changes, so callers must only read the result. */
    public List<Map<String, Object>> list(long uid, long langId) {
        access.need(uid, langId, Access.VIEWER);
        return listed.get(uid + ":" + langId, () -> computeList(langId));
    }

    private List<Map<String, Object>> computeList(long langId) {
        List<Map<String, Object>> out = new ArrayList<>();
        Ctx ctx = null;
        for (Map<String, Object> s : db.rows("select * from sentences where language_id=? order by coalesce(group_no, 2147483647), coalesce(sub_no, 0), id", langId)) {
            if (ctx == null) ctx = new Ctx(langId);
            Map<String, Object> m = new LinkedHashMap<>(s);
            m.put("built", build(ctx, (String) s.get("source"), ((Number) s.get("year")).intValue()));
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> preview(long uid, long langId, String source, int year) {
        access.need(uid, langId, Access.VIEWER);
        return build(new Ctx(langId), source, year);
    }

    /**
     * For building many sentences of one language (a text at several years): the dictionary and the sound changes are
     * loaded once, and each word is evolved once, instead of once per sentence. Use within one request.
     */
    public java.util.function.BiFunction<String, Integer, Map<String, Object>> builder(long uid, long langId) {
        access.need(uid, langId, Access.VIEWER);
        Ctx c = new Ctx(langId);
        return (source, year) -> build(c, source, year);
    }

    public long save(long uid, long langId, String source, int year, String translation, String notes, Integer group, Integer sub, String kind) {
        access.need(uid, langId, Access.EDITOR);
        if (source == null || source.isBlank()) throw new ApiException(400, "Write a sentence first.");
        if (group == null) group = (int) db.count("select coalesce(max(group_no), 0) from sentences where language_id=?", langId) + 1;
        if (sub == null) sub = (int) db.count("select coalesce(max(sub_no), 0) from sentences where language_id=? and group_no=?", langId, group) + 1;
        return db.insert("insert into sentences (language_id, year, source, translation, notes, group_no, sub_no, kind) values (?,?,?,?,?,?,?,?)",
                langId, year, source.trim(), translation, notes, group, sub, kind);
    }

    public void update(long uid, long id, String source, int year, String translation, String notes, Integer group, Integer sub, String kind) {
        Map<String, Object> s = db.one("select * from sentences where id=?", id);
        if (s == null) throw new ApiException(404, "No such sentence.");
        access.need(uid, Db.num(s.get("language_id")), Access.EDITOR);
        if (source == null || source.isBlank()) throw new ApiException(400, "Write a sentence first.");
        db.update("update sentences set source=?, year=?, translation=?, notes=?, group_no=?, sub_no=?, kind=? where id=?",
                source.trim(), year, translation, notes, group, sub, kind, id);
    }

    /** The sentence as it is at its own year and in its latest possible form, in its language and in every branch. */
    public Map<String, Object> versions(long uid, long id) {
        Map<String, Object> s = db.one("select * from sentences where id=?", id);
        if (s == null) throw new ApiException(404, "No such sentence.");
        long langId = Db.num(s.get("language_id"));
        access.need(uid, langId, Access.VIEWER);
        String source = (String) s.get("source");
        int year = ((Number) s.get("year")).intValue();
        List<Map<String, Object>> latest = new ArrayList<>();
        List<Long> langs = new ArrayList<>();
        langs.add(langId);
        for (long d : access.descendants(langId)) if (access.level(uid, d) >= Access.VIEWER) langs.add(d);
        for (long l : langs) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("lang_id", l);
            v.put("lang", access.language(l).get("name"));
            v.put("built", build(new Ctx(l), source, LATEST));
            latest.add(v);
        }
        Map<String, Object> out = new LinkedHashMap<>(s);
        out.put("built", build(new Ctx(langId), source, year));
        out.put("latest", latest);
        return out;
    }

    private static final int LATEST = 1_000_000;

    public void delete(long uid, long id) {
        Map<String, Object> s = db.one("select * from sentences where id=?", id);
        if (s == null) throw new ApiException(404, "No such sentence.");
        access.need(uid, Db.num(s.get("language_id")), Access.EDITOR);
        db.update("delete from sentences where id=?", id);
    }

    /** Everything needed to resolve words of one language, loaded once. */
    private final class Ctx {
        final long langId;
        final Evolver ev;
        final List<Long> pathNearestFirst = new ArrayList<>();
        final List<Long> pathRootFirst = new ArrayList<>();
        final List<Integer> splits = new ArrayList<>();
        final Map<Long, Map<String, Object>> words = new LinkedHashMap<>();
        final Map<Long, List<Meanings.Ev>> meanings = new HashMap<>();
        final Map<Long, List<Losses.Loss>> losses = new HashMap<>();
        final Map<Long, String> langNames = new HashMap<>();
        final Map<Long, List<Map<String, Object>>> forms = new HashMap<>();
        final Map<Long, List<Evolver.Override>> overrides = new HashMap<>();
        /** A word or form run through the sound changes, kept for the next sentence or year that needs it. */
        final Map<String, List<Evolver.Row>> evolved = new HashMap<>();
        final String vowels;

        // ---- for stacking endings (loaded on first use)
        static final Pattern BAD = Pattern.compile("(?!)");
        List<Map<String, Object>> stackRules;
        final Map<String, Integer> groupPos = new HashMap<>();
        Map<String, String> stackClasses;
        String stackVowels;
        private final Map<Long, Pattern> conds = new HashMap<>();
        private final Map<Long, List<Evolver.Row>> affixRows = new HashMap<>();
        /** Set by stack() when a derivation was built on the fly (not saved as a word): what "Save as a word" would save. */
        Map<String, Object> lastDerive;

        void loadStack() {
            if (stackRules != null) return;
            stackRules = new ArrayList<>();
            for (long l : pathNearestFirst) {   // a branch's own rules come before its ancestors'
                stackRules.addAll(db.rows("select * from form_rules where language_id=? order by ord, id", l));
                for (Map<String, Object> g : db.rows("select name, position from form_groups where language_id=?", l))
                    groupPos.putIfAbsent(((String) g.get("name")).trim().toLowerCase(), ((Number) g.get("position")).intValue());
            }
            int next = 100_000;   // groups without a position: in the order they first appear
            for (Map<String, Object> r : stackRules) { String g = grp(r); if (!g.isEmpty() && !groupPos.containsKey(g)) groupPos.put(g, next++); }
            stackClasses = new LinkedHashMap<>();
            for (long l : pathRootFirst) stackClasses.putAll(Patterns.parseClasses((String) access.language(l).get("classes")));
            String v = stackClasses.get("V");
            stackVowels = v == null || v.isEmpty() ? "aeiouy" : v;
        }

        /** The rules for one ending name that fit the word's type: that exact name, else the first name starting with it. */
        List<Map<String, Object>> stackRulesFor(Map<String, Object> w, String part) {
            return stackRulesFor((String) w.get("pos"), part);
        }

        List<Map<String, Object>> stackRulesFor(String wordPos, String part) {
            loadStack();
            String want = part.trim().toLowerCase();
            if (want.isEmpty()) return null;
            List<Map<String, Object>> exact = new ArrayList<>();
            String prefixLabel = null;
            for (Map<String, Object> r : stackRules) {
                if (!posMatches((String) r.get("pos"), wordPos)) continue;
                String l = ((String) r.get("label")).toLowerCase();
                if (l.equals(want)) exact.add(r);
                else if (prefixLabel == null && l.startsWith(want)) prefixLabel = l;
            }
            if (!exact.isEmpty()) return exact;
            if (prefixLabel == null) return null;
            List<Map<String, Object>> pre = new ArrayList<>();
            for (Map<String, Object> r : stackRules)
                if (posMatches((String) r.get("pos"), wordPos) && ((String) r.get("label")).equalsIgnoreCase(prefixLabel)) pre.add(r);
            return pre;
        }

        /** Letters and digits only, lower case: "Past (perfect)" and "past-perfect" read the same. */
        static String norm(String s) {
            StringBuilder b = new StringBuilder();
            s.codePoints().filter(Character::isLetterOrDigit).forEach(cp -> b.appendCodePoint(Character.toLowerCase(cp)));
            return b.toString();
        }

        /** The names a word can take as an ending: its stored forms and the form rules for its type. */
        List<String> labelsFor(Map<String, Object> w) {
            loadStack();
            java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
            for (Map<String, Object> f : forms.getOrDefault(Db.num(w.get("id")), List.of())) if (f.get("label") != null) out.add((String) f.get("label"));
            for (Map<String, Object> r : stackRules)
                if (posMatches((String) r.get("pos"), (String) w.get("pos")) && r.get("label") != null) out.add((String) r.get("label"));
            return new ArrayList<>(out);
        }

        /**
         * The one ending name that the written label clearly means when it isn't exact: the same letters ignoring case,
         * spaces and brackets ("past-perfect" for "Past (perfect)"), or the start of such a name ("past-per").
         * Null when none, or when several fit.
         */
        String closeLabel(Map<String, Object> w, String label) {
            String n = norm(label);
            if (n.length() < 3) return null;
            String found = null;
            for (String cand : labelsFor(w)) {
                String cn = norm(cand);
                if (cn.equals(n) || cn.startsWith(n)) {
                    if (found != null && !norm(found).equals(cn)) return null;
                    if (found == null) found = cand;
                }
            }
            return found;
        }

        /** Names that look a little like the label, for "did you mean". */
        List<String> likeLabels(Map<String, Object> w, String label) {
            String n = norm(label);
            List<String> out = new ArrayList<>();
            if (n.length() < 2) return out;
            String head = n.substring(0, 2);
            for (String cand : labelsFor(w)) {
                String cn = norm(cand);
                if (cn.contains(n) || n.contains(cn) || cn.startsWith(head)) out.add(cand);
                if (out.size() >= 4) break;
            }
            return out;
        }

        boolean hasExactRule(Map<String, Object> w, String label) {
            loadStack();
            for (Map<String, Object> r : stackRules)
                if (posMatches((String) r.get("pos"), (String) w.get("pos")) && ((String) r.get("label")).equalsIgnoreCase(label.trim())) return true;
            return false;
        }

        Pattern cond(Map<String, Object> r) {
            String c = (String) r.get("cond_re");
            if (c == null || c.isBlank()) return null;
            return conds.computeIfAbsent(Db.num(r.get("id")), k -> {
                try { return Patterns.compile(c, stackClasses); } catch (IllegalArgumentException e) { return BAD; }
            });
        }

        final Map<Long, Pattern> strips = new HashMap<>();

        /** What a rule takes off the end of the word before its ending is added (null: nothing, or a pattern that does not compile). */
        Pattern strip(Map<String, Object> r) {
            String s = (String) r.get("strip_re");
            if (s == null || s.isBlank()) return null;
            Pattern got = strips.computeIfAbsent(Db.num(r.get("id")), k -> {
                try { return Patterns.compile(s, stackClasses); } catch (IllegalArgumentException e) { return BAD; }
            });
            return got == BAD ? null : got;
        }

        /** The ending of a rule at a year: its linked dictionary word as it sounded then, or the fixed affix. */
        String affixAt(Map<String, Object> r, int y) {
            String affix = r.get("affix") == null ? "" : (String) r.get("affix");
            if (r.get("affix_word_id") == null) return affix;
            long aw = Db.num(r.get("affix_word_id"));
            Map<String, Object> aword = words.containsKey(aw) ? words.get(aw) : db.one("select * from words where id=?", aw);
            if (aword == null) return affix;
            List<Evolver.Row> rows = affixRows.computeIfAbsent(aw, k -> ev.evolve(Db.num(aword.get("language_id")), (String) aword.get("form"),
                    ((Number) aword.get("year")).intValue(), overrides.getOrDefault(k, List.of())));
            String at = FormMath.formAt(rows, pathNearestFirst, y);
            return at == null || at.isEmpty() ? affix : at;
        }

        Ctx(long langId) {
            this.langId = langId;
            Map<String, Object> lang = access.language(langId);
            long worldId = Db.num(lang.get("world_id"));
            this.ev = evolvers.build(worldId, null);
            pathNearestFirst.add(langId);
            pathNearestFirst.addAll(access.ancestors(langId));
            for (int i = pathNearestFirst.size() - 1; i >= 0; i--) pathRootFirst.add(pathNearestFirst.get(i));
            for (int i = 1; i < pathRootFirst.size(); i++) {
                Map<String, Object> l = access.language(pathRootFirst.get(i));
                splits.add(l.get("split_year") == null ? null : ((Number) l.get("split_year")).intValue());
            }
            String v = "aeiouy";
            Map<String, String> classes = Patterns.parseClasses((String) lang.get("classes"));
            if (classes.get("V") != null && !classes.get("V").isEmpty()) v = classes.get("V");
            vowels = v;
            for (long l : pathNearestFirst) {
                for (Map<String, Object> w : db.rows("select * from words where language_id=? order by year, id", l)) words.put(Db.num(w.get("id")), w);
                for (Map<String, Object> m : db.rows("select m.* from word_meanings m join words w on w.id=m.word_id where w.language_id=?", l)) {
                    if (m.get("pos") != null && !m.get("pos").toString().isBlank()) meaningTypes.computeIfAbsent(Db.num(m.get("word_id")), k -> new ArrayList<>()).add(m);
                    meanings.computeIfAbsent(Db.num(m.get("word_id")), k -> new ArrayList<>())
                            .add(new Meanings.Ev(Db.num(m.get("lang_id")), ((Number) m.get("year")).intValue(), (String) m.get("mode"), (String) m.get("meaning")));
                }
                for (Map<String, Object> x : db.rows("select x.* from word_losses x join words w on w.id=x.word_id where w.language_id=?", l)) {
                    losses.computeIfAbsent(Db.num(x.get("word_id")), k -> new ArrayList<>())
                            .add(new Losses.Loss(Db.num(x.get("lang_id")), ((Number) x.get("year")).intValue()));
                }
                langNames.put(l, (String) access.language(l).get("name"));
                for (Map<String, Object> f : db.rows("select f.* from word_forms f join words w on w.id=f.word_id where w.language_id=? order by f.id", l)) {
                    forms.computeIfAbsent(Db.num(f.get("word_id")), k -> new ArrayList<>()).add(f);
                }
                for (Map<String, Object> o : db.rows("select o.* from word_overrides o join words w on w.id=o.word_id where w.language_id=?", l)) {
                    overrides.computeIfAbsent(Db.num(o.get("word_id")), k -> new ArrayList<>())
                            .add(new Evolver.Override(Db.num(o.get("lang_id")), ((Number) o.get("year")).intValue(), (String) o.get("form")));
                }
            }
        }

        /** A word whose form is a cross-reference (see "wind") is replaced by the word it points to. */
        Map<String, Object> deref(Map<String, Object> w) {
            Map<String, Object> cur = w;
            for (int hop = 0; hop < 5; hop++) {
                Refs.Ref ref = Refs.parse((String) cur.get("form"));
                if (ref == null) return cur;
                Map<String, Object> next = null;
                if (ref.id() != null) next = words.get(ref.id());
                else {
                    for (Map<String, Object> c : words.values()) {
                        if (c != cur && Refs.norm((String) c.get("gloss")).equals(Refs.norm(ref.gloss())) && Refs.parse((String) c.get("form")) == null) {
                            if (next == null || Db.num(c.get("language_id")) == Db.num(cur.get("language_id"))) next = c;
                        }
                    }
                }
                if (next == null) return null;
                cur = next;
            }
            return null;
        }

        /** Words that can carry this text as a meaning in this language at this year. */
        List<Map<String, Object>> candidates(String text, int year) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> w : words.values()) {
                if (((Number) w.get("year")).intValue() > year) continue;
                Losses.Loss lost = lostIn(w);
                if (lost != null && lost.year() <= year) continue;
                if (means(w, text, year)) out.add(w);
            }
            return out;
        }

        private boolean means(Map<String, Object> w, String text, int year) {
            long src = Db.num(w.get("language_id"));
            int from = pathRootFirst.indexOf(src);
            List<Long> sub = pathRootFirst.subList(from, pathRootFirst.size());
            List<Integer> cuts = splits.subList(Math.min(from, splits.size()), splits.size());
            for (String sense : Meanings.senses((String) w.get("gloss"), meanings.getOrDefault(Db.num(w.get("id")), List.of()), sub, cuts, year)) {
                if (norm(sense).equals(norm(text))) return true;
            }
            return false;
        }

        /** Meanings that come with a word type of their own, by word. */
        final Map<Long, List<Map<String, Object>>> meaningTypes = new HashMap<>();

        /** The type the word has in this meaning here at this year (from a meaning change with a type), or null. */
        String typeFor(Map<String, Object> w, String text, int year) {
            String out = null;
            int best = Integer.MIN_VALUE;
            for (Map<String, Object> m : meaningTypes.getOrDefault(Db.num(w.get("id")), List.of())) {
                int y = ((Number) m.get("year")).intValue();
                if (y > year || y < best || !pathNearestFirst.contains(Db.num(m.get("lang_id")))) continue;
                if (!norm((String) m.get("meaning")).equals(norm(text))) continue;
                best = y;
                out = m.get("pos").toString().trim();
            }
            return out;
        }

        /** When the word stops being used in this language (its own loss or one that keeps it from reaching here), or null. */
        Losses.Loss lostIn(Map<String, Object> w) {
            List<Losses.Loss> ls = losses.get(Db.num(w.get("id")));
            if (ls == null) return null;
            int from = pathRootFirst.indexOf(Db.num(w.get("language_id")));
            return Losses.lostAt(ls, pathRootFirst.subList(from, pathRootFirst.size()), splits.subList(Math.min(from, splits.size()), splits.size()));
        }

        /** Why there is no word for the text in the year: lost before it, or not coined yet. Null if neither. */
        String why(String text, int year) {
            List<String> tries = new ArrayList<>();
            tries.add(text);
            for (int dash = text.lastIndexOf('-'); dash > 0; dash = text.lastIndexOf('-', dash - 1)) tries.add(text.substring(0, dash).trim());
            for (String t : tries) {
                String lostWhy = null, laterWhy = null;
                int laterYear = Integer.MAX_VALUE;
                for (Map<String, Object> w : words.values()) {
                    int coined = ((Number) w.get("year")).intValue();
                    if (!means(w, t, Math.max(year, coined))) continue;
                    Losses.Loss lost = lostIn(w);
                    if (coined <= year && lost != null && lost.year() <= year) {
                        if (lostWhy == null) lostWhy = "'" + w.get("gloss") + "' was lost in " + langNames.getOrDefault(lost.langId(), "?") + " in " + lost.year()
                                + (lost.langId() == langId ? "" : ", before " + langNames.getOrDefault(langId, "this language") + " split off");
                    } else if (coined > year && coined < laterYear) {
                        laterYear = coined;
                        laterWhy = "'" + w.get("gloss") + "' isn't coined until " + coined;
                    }
                }
                if (lostWhy != null) return lostWhy;
                if (laterWhy != null) return laterWhy;
            }
            return null;
        }
    }

    /** Glosses imported from the workbook may be written with their own parentheses, like (you-obj). */
    private static String norm(String t) {
        String x = t.trim().toLowerCase();
        if (x.startsWith("(") && x.endsWith(")") && x.length() > 2) x = x.substring(1, x.length() - 1).trim();
        return x;
    }

    private static Map<String, Object> part(String input) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("input", input);
        return p;
    }

    private static void gap(Map<String, Object> p, String why) {
        p.put("ok", false);
        p.put("reason", why);
    }

    /** Result of looking a text up: the word and an optional form label. */
    private record Hit(Map<String, Object> word, String label, String note) {}

    private Hit lookup(Ctx c, String t, int year) {
        Matcher idm = ID.matcher(t);
        String label = null;
        if (idm.find()) {
            Map<String, Object> w = c.words.get(Long.parseLong(idm.group(1)));
            if (w != null) {
                String rest = t.substring(0, idm.start()).trim();
                int dash = rest.indexOf('-');   // "-plural#12" or "seal-plural#12": the number picks the word, the rest are endings
                if (dash >= 0 && dash < rest.length() - 1) label = rest.substring(dash + 1).trim();
                return new Hit(w, label, null);
            }
        }
        List<Map<String, Object>> hits = c.candidates(t, year);
        if (!hits.isEmpty()) return new Hit(hits.get(0), null, hits.size() > 1 ? hits.size() + " words match; used #" + hits.get(0).get("id") + describeType(hits.get(0)) + " (write " + t + "#id to choose)" : null);
        int dash = t.lastIndexOf('-');
        while (dash > 0) {
            String g = t.substring(0, dash).trim(), lab = t.substring(dash + 1).trim();
            hits = c.candidates(g, year);
            if (!hits.isEmpty()) {
                final String meant = g;
                hits = hits.stream().map(x -> typed(c, x, meant, year)).toList();
                Map<String, Object> pick = hits.get(0);
                for (Map<String, Object> cand : hits) if (storedForm(c, Db.num(cand.get("id")), lab) != null) { pick = cand; break; }
                if (storedForm(c, Db.num(pick.get("id")), lab) == null)   // else: the first word that can take these endings (a noun for plural, not an adjective)
                    for (Map<String, Object> cand : hits) if (canTake(c, cand, lab)) { pick = cand; break; }
                return new Hit(pick, lab, hits.size() > 1 ? hits.size() + " words mean '" + g + "'; used #" + pick.get("id") + describeType(pick)
                        + " (write " + g + "-" + lab + "#id to choose)" : null);
            }
            dash = t.lastIndexOf('-', dash - 1);
        }
        return null;
    }

    /** A labelled form: the form at the year (or why there is none), a note, and how it is glossed (".definite", "-plural-definite"). */
    private record Res(String form, String reason, String note, String glossLabel) {}

    /**
     * The form of a word called label at a year. A stored form with that name wins (made by a rule, by hand, or irregular).
     * Several endings joined by "-" (plural-definite) are stacked: put on one after the other in the order of their groups
     * on the Word forms tab, whatever order they are written in.
     */
    private Res labelled(Ctx c, Map<String, Object> w, String label, int year) {
        Res r = labelledExact(c, w, label, year);
        if (r.form() != null) return r;
        // it failed: take the one name it clearly means ("past-per" for "Past (perfect)") if there is one, and say so
        String close = c.closeLabel(w, label);
        if (close == null || close.equalsIgnoreCase(label.trim())) return r;
        Res again = labelledExact(c, w, close, year);
        if (again.form() == null) return r;
        String said = "used '" + close + "' for '" + label.trim() + "'";
        return new Res(again.form(), again.reason(), again.note() == null ? said : said + "; " + again.note(), again.glossLabel());
    }

    private Res labelledExact(Ctx c, Map<String, Object> w, String label, int year) {
        long wid = Db.num(w.get("id"));
        int wyear = ((Number) w.get("year")).intValue();
        Map<String, Object> exact = storedFor(c, w, label);
        List<String> parts = new ArrayList<>();
        for (String x : label.split("-")) if (!x.isBlank()) parts.add(x.trim());
        if (exact == null && parts.size() > 1) return stack(c, w, parts, year);
        if (exact == null && c.hasExactRule(w, label)) return stack(c, w, parts, year);   // a rule of that very name beats a longer stored name
        Map<String, Object> fr = exact != null ? exact : findFor(c, w, label);
        if (fr == null) {
            if (parts.size() == 1 && c.stackRulesFor(w, label) != null) return stack(c, w, parts, year);   // a rule exists but the word has no stored form yet
            List<String> have = new ArrayList<>();
            for (Map<String, Object> f : c.forms.getOrDefault(wid, List.of())) have.add((String) f.get("label"));
            return new Res(null, "'" + w.get("gloss") + "' (#" + wid + (w.get("pos") == null || w.get("pos").toString().isBlank() ? "" : ", " + w.get("pos")) + ") has no '" + label + "' form; it has: " + (have.isEmpty() ? "none" : String.join(", ", have))
                    + (c.likeLabels(w, label).isEmpty() ? "" : ". Did you mean: " + String.join(", ", c.likeLabels(w, label)) + "?"), null, null);
        }
        String note = exact == null && !((String) fr.get("label")).equalsIgnoreCase(label.trim())
                ? "'" + w.get("gloss") + "' has no '" + label.trim() + "' form; used '" + fr.get("label") + "'" : null;
        int fy = fr.get("year") == null ? wyear : ((Number) fr.get("year")).intValue();
        if (fy > year) return new Res(null, "the '" + fr.get("label") + "' form of '" + w.get("gloss") + "' is not in use until " + fy, note, null);
        String form = formAtYear(c, wid, (String) fr.get("form"), fy, year, fr);
        if (form == null) return new Res(null, "'" + w.get("gloss") + "' is not in " + access.language(c.langId).get("name") + " (coined after the split)", note, null);
        return new Res(form, null, note, "." + fr.get("label"));
    }

    /**
     * A reference (seal → holy) with a type of its own is used as that type: holy's form with the noun endings.
     * The target's stored forms belong to the target's type, so they are left aside then.
     */
    private static Map<String, Object> asUsed(Map<String, Object> w0, Map<String, Object> w) {
        if (w0 == w || w0 == null || w == null) return w;
        Object own = w0.get("pos");
        if (own == null || own.toString().isBlank() || own.toString().trim().equalsIgnoreCase(String.valueOf(w.get("pos")).trim())) return w;
        Map<String, Object> x = new LinkedHashMap<>(w);
        x.put("pos", own);
        x.put(OWN_TYPE, true);
        return x;
    }

    private static final String OWN_TYPE = "__reference_type";

    /** The word as used in this meaning: with the meaning's own type when it has one (holy, used as "seal", is a noun). */
    private static Map<String, Object> typed(Ctx c, Map<String, Object> w, String text, int year) {
        String t = c.typeFor(w, text, year);
        if (t == null || t.equalsIgnoreCase(String.valueOf(w.get("pos")).trim())) return w;
        Map<String, Object> x = new LinkedHashMap<>(w);
        x.put("pos", t);
        x.put(OWN_TYPE, true);
        return x;
    }

    private Map<String, Object> storedFor(Ctx c, Map<String, Object> w, String label) {
        return Boolean.TRUE.equals(w.get(OWN_TYPE)) ? null : storedForm(c, Db.num(w.get("id")), label);
    }

    private Map<String, Object> findFor(Ctx c, Map<String, Object> w, String label) {
        return Boolean.TRUE.equals(w.get(OWN_TYPE)) ? null : findForm(c, Db.num(w.get("id")), label);
    }

    private static String describeType(Map<String, Object> w) {
        Object pos = w.get("pos");
        return pos == null || pos.toString().isBlank() ? "" : " (" + pos + ")";
    }

    /** Can the word take these endings: a stored form, or a form rule for its type for every one of them? */
    private boolean canTake(Ctx c, Map<String, Object> w, String label) {
        long wid = Db.num(w.get("id"));
        if (storedFor(c, w, label) != null || findFor(c, w, label) != null) return true;
        List<String> parts = new ArrayList<>();
        for (String part : label.split("-")) if (!part.isBlank()) parts.add(part.trim());
        Plan p = plan(c, w, parts);
        for (String part : p.rest())
            if (c.stackRulesFor(p.finalPos(), part) == null && (!p.chain().isEmpty() || storedFor(c, w, part) == null)) return false;
        return true;
    }

    private Map<String, Object> storedForm(Ctx c, long wordId, String label) {
        for (Map<String, Object> f : c.forms.getOrDefault(wordId, List.of()))
            if (((String) f.get("label")).equalsIgnoreCase(label.trim())) return f;
        return null;
    }

    private static boolean posMatches(String rulePos, String wordPos) {
        if (rulePos == null || rulePos.isBlank()) return true;
        if (wordPos == null) return false;
        for (String p : rulePos.split(",")) if (p.trim().equalsIgnoreCase(wordPos.trim())) return true;
        return false;
    }

    private static String grp(Map<String, Object> r) {
        return r.get("grp") == null ? "" : ((String) r.get("grp")).trim().toLowerCase();
    }

    private static Integer ruleYear(Map<String, Object> r) {
        return r.get("year") == null ? null : ((Number) r.get("year")).intValue();
    }

    /** The language this line of descent is in at a year: the deepest language on the path that has split off by then. */
    private long langAt(Ctx c, int y) {
        for (int i = c.pathRootFirst.size() - 1; i >= 1; i--) {
            Integer sp = c.splits.get(i - 1);
            if (sp != null && sp <= y) return c.pathRootFirst.get(i);
        }
        return c.pathRootFirst.get(0);
    }

    /** Endings stacked onto a word (or onto its stored form for the first of them), at a year. */
    /**
     * (verb)(seal-past): a part that is the dictionary word linked to a derivation rule (the "verb" maker) becomes that
     * derivation on its neighbour, as if written (seal-verb-past). Only when the neighbour can take it; else parts are joined as before.
     */
    private List<String> mergeDerivations(Ctx c, List<String> group, int year) {
        if (group.size() < 2) return group;
        c.loadStack();
        Map<Long, Map<String, Object>> byAffix = new HashMap<>();
        for (Map<String, Object> r : c.stackRules) if (isDerivation(r) && r.get("affix_word_id") != null) byAffix.putIfAbsent(Db.num(r.get("affix_word_id")), r);
        if (byAffix.isEmpty()) return group;
        List<String> out = new ArrayList<>(group);
        for (int i = 0; i < out.size(); i++) {
            String t = out.get(i);
            if (t.startsWith("=") || t.contains("-")) continue;
            List<Map<String, Object>> hits;
            Matcher idm = ID.matcher(t);
            if (idm.find()) {
                Map<String, Object> byId = c.words.get(Long.parseLong(idm.group(1)));
                hits = byId == null ? List.of() : List.of(byId);
            } else hits = c.candidates(t, year);
            Map<String, Object> rule = null;
            for (Map<String, Object> h : hits) { rule = byAffix.get(Db.num(h.get("id"))); if (rule != null) break; }
            if (rule == null) continue;
            int k = "prefix".equalsIgnoreCase((String) rule.get("placement")) ? i + 1 : i - 1;
            if (k < 0 || k >= out.size() || out.get(k).startsWith("=")) continue;
            String target = withLabel(out.get(k), (String) rule.get("label"));
            Hit th = lookup(c, target, year);
            if (th == null || th.label() == null || !canTake(c, th.word(), th.label())) continue;
            out.set(k, target);
            out.remove(i);
            i--;
        }
        return out;
    }

    private static String withLabel(String t, String label) {
        Matcher m = ID.matcher(t);
        return m.find() ? t.substring(0, m.start()).trim() + "-" + label + t.substring(m.start()) : t + "-" + label;
    }

    /**
     * What saving a derivation of a word as a word of its own gives: {word_id, label, gloss, pos, year, form, from_gloss}.
     * The year is when the derivation comes into use (not before the language splits off); the form is the one then.
     */
    public Map<String, Object> derivedPreview(long uid, long langId, long wordId, String label) {
        access.need(uid, langId, Access.VIEWER);
        Ctx c = new Ctx(langId);
        Map<String, Object> w0 = c.words.get(wordId);
        if (w0 == null) throw new ApiException(404, "That word isn't in this language or its ancestors.");
        Map<String, Object> w = c.deref(w0);
        if (w == null) throw new ApiException(400, "The word points to a word that doesn't exist.");
        w = asUsed(w0, w);
        List<String> parts = new ArrayList<>();
        for (String x : String.valueOf(label).split("-")) if (!x.isBlank()) parts.add(x.trim());
        Plan p = plan(c, w, parts);
        if (p.chain().isEmpty() || !p.rest().isEmpty() || p.chain().size() != 1)
            throw new ApiException(400, "'" + label + "' isn't a derivation for '" + w0.get("gloss") + "' (a form rule that makes a new word, on the Word forms tab).");
        Map<String, Object> saved = savedDerived(c, wordId, p.chain().get(0).label());
        if (saved != null) throw new ApiException(409, "Already saved as '" + saved.get("gloss") + "' (#" + saved.get("id") + ").");
        int y = ((Number) w.get("year")).intValue();
        Integer earliest = null;
        boolean open = false;
        for (Map<String, Object> r : p.chain().get(0).rules()) {
            Integer ry = ruleYear(r);
            if (ry == null) { open = true; break; }
            earliest = earliest == null ? ry : Math.min(earliest, ry);
        }
        if (!open && earliest != null) y = Math.max(y, earliest);
        Object split = access.language(langId).get("split_year");
        if (split != null && ((Number) split).intValue() > y && Db.num(w0.get("language_id")) != langId) y = ((Number) split).intValue();
        Res r = labelled(c, w, p.chain().get(0).label(), y);
        if (r.form() == null) throw new ApiException(400, r.reason() == null ? "It can't be built." : r.reason());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("word_id", wordId);
        out.put("label", p.chain().get(0).label());
        out.put("gloss", p.chain().get(0).newGloss().replace("{gloss}", String.valueOf(w0.get("gloss"))));
        out.put("pos", p.chain().get(0).newPos());
        out.put("year", y);
        out.put("form", r.form());
        out.put("from_gloss", w0.get("gloss"));
        return out;
    }

    private static boolean isDerivation(Map<String, Object> r) {
        return r.get("new_pos") != null && !r.get("new_pos").toString().isBlank();
    }

    /** A derivation step: the rules for it and the type and meaning the word gets. */
    private record Der(String label, List<Map<String, Object>> rules, String newPos, String newGloss) {}

    /** How endings apply to a word: derivations first (each changes the type), then the rest, looked up for the final type. */
    private record Plan(List<Der> chain, List<String> rest, String finalPos) {}

    private Plan plan(Ctx c, Map<String, Object> w, List<String> parts) {
        List<String> rest = new ArrayList<>(parts);
        List<Der> chain = new ArrayList<>();
        String pos = (String) w.get("pos");
        for (boolean more = true; more; ) {
            more = false;
            for (String part : rest) {
                List<Map<String, Object>> rules = c.stackRulesFor(pos, part);
                if (rules == null || !isDerivation(rules.get(0))) continue;
                Map<String, Object> r0 = rules.get(0);
                String g = r0.get("new_gloss") == null || r0.get("new_gloss").toString().isBlank() ? "{gloss}" : r0.get("new_gloss").toString().trim();
                chain.add(new Der((String) r0.get("label"), rules, r0.get("new_pos").toString().trim(), g));
                pos = r0.get("new_pos").toString().trim();
                rest.remove(part);
                more = true;
                break;
            }
        }
        return new Plan(chain, rest, pos);
    }

    /** A word saved from a derivation of this word (derived_from, derived_label), or null. */
    private Map<String, Object> savedDerived(Ctx c, long wordId, String label) {
        Map<String, Object> best = null;
        for (Map<String, Object> x : c.words.values()) {
            if (x.get("derived_from") == null || Db.num(x.get("derived_from")) != wordId) continue;
            if (!label.equalsIgnoreCase(String.valueOf(x.get("derived_label")).trim())) continue;
            if (best == null || Db.num(x.get("language_id")) == c.langId) best = x;
        }
        return best;
    }

    /** Endings stacked onto a word (or onto its stored form for the first of them), at a year. */
    private Res stack(Ctx c, Map<String, Object> w, List<String> parts, int year) {
        long wid = Db.num(w.get("id"));
        int wyear = ((Number) w.get("year")).intValue();
        Plan plan = plan(c, w, parts);
        if (!plan.chain().isEmpty()) {
            // saved as a word of its own: that word is used, with its own forms, meaning changes and losses
            Map<String, Object> saved = savedDerived(c, wid, plan.chain().get(0).label());
            if (saved != null && ((Number) saved.get("year")).intValue() <= year) {
                Losses.Loss lost = c.lostIn(saved);
                String sg = "-" + plan.chain().get(0).label();
                if (lost != null && lost.year() <= year)
                    return new Res(null, "'" + saved.get("gloss") + "' (#" + saved.get("id") + ") was lost in " + c.langNames.getOrDefault(lost.langId(), "?") + " in " + lost.year(), null, sg);
                List<String> after = new ArrayList<>();
                for (int i = 1; i < plan.chain().size(); i++) after.add(plan.chain().get(i).label());
                after.addAll(plan.rest());
                String note = "used the saved word '" + saved.get("gloss") + "' (#" + saved.get("id") + ")";
                if (after.isEmpty()) {
                    String f = formAtYear(c, Db.num(saved.get("id")), (String) saved.get("form"), ((Number) saved.get("year")).intValue(), year);
                    return f == null ? new Res(null, "'" + saved.get("gloss") + "' is not in " + access.language(c.langId).get("name"), note, sg) : new Res(f, null, note, sg);
                }
                Res r = labelled(c, saved, String.join("-", after), year);
                return new Res(r.form(), r.reason(), r.note() == null ? note : note + "; " + r.note(), sg + (r.glossLabel() == null ? "" : r.glossLabel().replaceFirst("^\\.", "-")));
            }
            Der first = plan.chain().get(0);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("word_id", wid);
            d.put("label", first.label());
            d.put("gloss", first.newGloss().replace("{gloss}", String.valueOf(w.get("gloss"))));
            d.put("pos", first.newPos());
            c.lastDerive = d;
        }
        record Slot(String label, String group, List<Map<String, Object>> rules, int deriv) {}
        List<Slot> slots = new ArrayList<>();
        for (int i = 0; i < plan.chain().size(); i++) slots.add(new Slot(plan.chain().get(i).label(), "", plan.chain().get(i).rules(), i));
        for (String part : plan.rest()) {
            List<Map<String, Object>> rules = c.stackRulesFor(plan.finalPos(), part);
            if (rules == null) {
                Map<String, Object> st = plan.chain().isEmpty() ? storedFor(c, w, part) : null;
                if (st != null && slots.isEmpty()) { slots.add(new Slot((String) st.get("label"), "", List.of(), -1)); continue; }
                String pos = plan.finalPos();
                return new Res(null, "no form rule called '" + part + "' for '" + w.get("gloss") + "' (#" + wid + (pos == null || pos.isBlank() ? ", which has no type"
                        : plan.chain().isEmpty() ? ", type " + pos : ", made a " + pos + " by '" + plan.chain().get(plan.chain().size() - 1).label() + "'") + ") on the Word forms tab", null, null);
            }
            slots.add(new Slot((String) rules.get(0).get("label"), grp(rules.get(0)), rules, -1));
        }
        for (int i = 0; i < slots.size(); i++) for (int j = i + 1; j < slots.size(); j++)
            if (slots.get(i).deriv() < 0 && slots.get(j).deriv() < 0 && !slots.get(i).group().isEmpty() && slots.get(i).group().equals(slots.get(j).group()))
                return new Res(null, "'" + slots.get(i).label() + "' and '" + slots.get(j).label() + "' are both in the group '" + slots.get(i).group()
                        + "': a word takes only one ending from a group", null, null);
        List<Slot> ordered = new ArrayList<>(slots);
        ordered.sort(java.util.Comparator.comparingInt(sl -> sl.deriv() >= 0 ? Integer.MIN_VALUE + 1 + sl.deriv()   // derivations first, in turn
                : sl.rules().isEmpty() ? Integer.MIN_VALUE   // a stored form with no rule (irregular) is the base
                : sl.group().isEmpty() ? Integer.MAX_VALUE : c.groupPos.getOrDefault(sl.group(), Integer.MAX_VALUE - 1)));
        List<String> names = new ArrayList<>();
        for (Slot sl : ordered) names.add(sl.label());
        String gloss = "-" + String.join("-", names);

        // start from the word, or from its stored form for the first ending (irregular or hand-made)
        String start = (String) w.get("form");
        int startYear = wyear, from = 0;
        String note = null;
        Map<String, Object> stored = plan.chain().isEmpty() ? storedFor(c, w, ordered.get(0).label()) : null;
        if (stored != null) {
            start = (String) stored.get("form");
            startYear = stored.get("year") == null ? wyear : ((Number) stored.get("year")).intValue();
            from = 1;
        }
        // the combined form comes into use when the last of its endings does
        int y0 = startYear;
        for (int i = from; i < ordered.size(); i++) {
            Integer earliest = null;
            boolean open = false;
            for (Map<String, Object> r : ordered.get(i).rules()) {
                Integer ry = ruleYear(r);
                if (ry == null) { open = true; break; }
                earliest = earliest == null ? ry : Math.min(earliest, ry);
            }
            if (!open && earliest != null) y0 = Math.max(y0, earliest);
        }
        if (y0 > year) return new Res(null, "'" + w.get("gloss") + gloss + "' is not in use until " + y0, null, gloss);
        String cur = formAtYear(c, wid, start, startYear, y0, stored);
        if (cur == null) return new Res(null, "'" + w.get("gloss") + "' is not in " + access.language(c.langId).get("name") + " (coined after the split)", null, gloss);
        for (int i = from; i < ordered.size(); i++) {
            Slot sl = ordered.get(i);
            Map<String, Object> rule = null;
            for (Map<String, Object> r : sl.rules()) {
                Integer ry = ruleYear(r);
                if (ry != null && ry > y0) continue;
                Pattern cond = c.cond(r);
                if (cond == Ctx.BAD) continue;
                if (cond != null && !Patterns.found(cond, cur)) continue;
                rule = r;
                break;
            }
            if (rule == null) return new Res(null, "no '" + sl.label() + "' rule fits '" + cur + "' in " + y0, note, gloss);
            String affix = c.affixAt(rule, y0);
            if (affix == null || affix.isEmpty()) return new Res(null, "the '" + sl.label() + "' ending has no form in " + y0, note, gloss);
            cur = FormMath.strip(cur, c.strip(rule), "prefix".equals(rule.get("placement")));
            cur = FormMath.attach(cur, (String) rule.get("placement"), affix, ((Number) rule.get("hiatus")).intValue() != 0, c.stackVowels);
        }
        List<Evolver.Row> rows = c.ev.evolve(langAt(c, y0), cur, y0, List.of());
        String form = FormMath.formAt(rows, c.pathNearestFirst, year);
        if (form == null) return new Res(null, "'" + w.get("gloss") + gloss + "' is not in " + access.language(c.langId).get("name"), note, gloss);
        return new Res(form, null, note, gloss);
    }

    /**
     * Every combination of endings a word can take (one or none from each group of the Word forms tab), built at a year:
     * {word, year, groups: [{name, labels}], rows: [{labels, form, reason}]}.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> paradigm(long uid, long langId, long wordId, Integer yearOrNull) {
        access.need(uid, langId, Access.VIEWER);
        Ctx c = new Ctx(langId);
        Map<String, Object> w0 = c.words.get(wordId);
        if (w0 == null) throw new ApiException(404, "That word isn't in this language or its ancestors.");
        Map<String, Object> w = c.deref(w0);
        if (w == null) throw new ApiException(400, "The word points to a word that doesn't exist.");
        w = asUsed(w0, w);
        c.loadStack();
        int year = yearOrNull == null ? ANY_YEAR : yearOrNull;
        Map<String, List<String>> groups = new LinkedHashMap<>();
        List<String> groupOrder = new ArrayList<>();
        List<String> derivLabels = new ArrayList<>();
        for (Map<String, Object> r : c.stackRules) {
            if (!posMatches((String) r.get("pos"), (String) w.get("pos"))) continue;
            if (isDerivation(r)) { if (derivLabels.stream().noneMatch(x -> x.equalsIgnoreCase((String) r.get("label")))) derivLabels.add((String) r.get("label")); continue; }
            String g = grp(r), label = (String) r.get("label");
            String key = g.isEmpty() ? "\u0000" + label.toLowerCase() : g;
            List<String> ls = groups.computeIfAbsent(key, k -> { groupOrder.add(k); return new ArrayList<>(); });
            if (ls.stream().noneMatch(x -> x.equalsIgnoreCase(label))) ls.add(label);
        }
        groupOrder.sort(java.util.Comparator.comparingInt(k -> k.startsWith("\u0000") ? Integer.MAX_VALUE : c.groupPos.getOrDefault(k, Integer.MAX_VALUE - 1)));
        List<List<String>> combos = new ArrayList<>();
        combos.add(new ArrayList<>());
        for (String g : groupOrder) {
            List<List<String>> next = new ArrayList<>();
            for (List<String> base : combos) {
                next.add(base);
                for (String l : groups.get(g)) { List<String> x = new ArrayList<>(base); x.add(l); next.add(x); }
                if (next.size() > 400) break;
            }
            combos = next;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (List<String> combo : combos) {
            if (rows.size() >= 200) break;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("labels", combo);
            if (combo.isEmpty()) {
                row.put("form", formAtYear(c, Db.num(w.get("id")), (String) w.get("form"), ((Number) w.get("year")).intValue(), year));
            } else {
                Res r = labelled(c, w, String.join("-", combo), year);
                row.put("form", r.form());
                if (r.reason() != null) row.put("reason", r.reason());
                if (r.note() != null) row.put("note", r.note());
                if (combo.size() > 1 && storedFor(c, w, combo.get(0)) != null) row.put("from_stored", combo.get(0));
            }
            rows.add(row);
        }
        List<Map<String, Object>> gl = new ArrayList<>();
        for (String g : groupOrder) gl.add(Map.of("name", g.startsWith("\u0000") ? "" : g, "labels", groups.get(g)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("word", Map.of("id", w.get("id"), "gloss", w.get("gloss"), "pos", w.get("pos") == null ? "" : w.get("pos")));
        out.put("year", yearOrNull);
        out.put("groups", gl);
        out.put("rows", rows);
        List<Map<String, Object>> derived = new ArrayList<>();
        for (String dl : derivLabels) {
            Map<String, Object> d = new LinkedHashMap<>();
            Plan pl = plan(c, w, List.of(dl));
            d.put("label", dl);
            d.put("pos", pl.finalPos());
            d.put("gloss", pl.chain().isEmpty() ? w.get("gloss") : pl.chain().get(0).newGloss().replace("{gloss}", String.valueOf(w0.get("gloss"))));
            Res r = labelled(c, w, dl, year);
            d.put("form", r.form());
            if (r.reason() != null) d.put("reason", r.reason());
            Map<String, Object> sv = savedDerived(c, Db.num(w0.get("id")), dl);
            if (sv != null) { d.put("saved_id", sv.get("id")); d.put("saved_gloss", sv.get("gloss")); d.put("saved_lang", sv.get("language_id")); }
            derived.add(d);
        }
        out.put("derived", derived);
        return out;
    }

    /** Form of a word by label: exact match first, then a label that starts with the text (obj finds object). */
    private Map<String, Object> findForm(Ctx c, long wordId, String label) {
        Map<String, Object> prefix = null;
        for (Map<String, Object> f : c.forms.getOrDefault(wordId, List.of())) {
            String l = ((String) f.get("label")).toLowerCase();
            String want = label.toLowerCase().trim();
            if (l.equals(want)) return f;
            if (prefix == null && !want.isEmpty() && l.startsWith(want)) prefix = f;
        }
        return prefix;
    }

    private String formAtYear(Ctx c, long wordId, String form, int startYear, int year) {
        return formAtYear(c, wordId, form, startYear, year, null);
    }

    /** stored: the stored form this is (or null): its levelling counts. */
    private String formAtYear(Ctx c, long wordId, String form, int startYear, int year, Map<String, Object> stored) {
        Map<String, Object> w = c.words.get(wordId);
        long src = Db.num(w.get("language_id"));
        List<Evolver.Override> level = FormMath.level(stored, src);
        List<Evolver.Row> rows = c.evolved.computeIfAbsent(wordId + "|" + startYear + "|" + form + (level.isEmpty() ? "" : "|L" + level.get(0).year()),
                k -> {
                    List<Evolver.Override> ovr = c.overrides.getOrDefault(wordId, List.of());
                    if (!level.isEmpty()) { ovr = new ArrayList<>(ovr); ovr.addAll(level); }
                    return c.ev.evolve(src, form, startYear, ovr);
                });
        if (src != c.langId && rows.stream().noneMatch(r -> r.langId() == c.langId)) return null;
        return FormMath.formAt(rows, c.pathNearestFirst, year);
    }

    private Map<String, Object> build(Ctx c, String source, int year) {
        List<Map<String, Object>> words = new ArrayList<>();
        List<String> surfaces = new ArrayList<>(), glosses = new ArrayList<>();
        int gaps = 0;
        for (List<String> group : SentenceParser.parse(source)) {
            group = mergeDerivations(c, group, year);
            String surface = null;
            List<String> gl = new ArrayList<>();
            List<Map<String, Object>> parts = new ArrayList<>();
            boolean bad = false;
            for (String t : group) {
                Map<String, Object> p = part(t);
                parts.add(p);
                if (t.startsWith("=")) {
                    p.put("ok", true);
                    p.put("form", t.substring(1));
                    p.put("gloss", "");
                    surface = surface == null ? t.substring(1) : surface + t.substring(1);
                    continue;
                }
                Hit h = lookup(c, t, year);
                if (h == null) { String why = c.why(t, year); gap(p, why == null ? "no word with that meaning" : why); p.put("missingWord", true); p.put("form", "[" + t + "?]"); bad = true; surface = (surface == null ? "" : surface) + "[" + t + "?]"; gl.add(t); continue; }
                Map<String, Object> w0 = h.word();
                Losses.Loss lostHit = c.lostIn(w0);
                if (lostHit != null && lostHit.year() <= year) {   // picked by id (meaning#12) although it's no longer used
                    gap(p, "'" + w0.get("gloss") + "' was lost in " + c.langNames.getOrDefault(lostHit.langId(), "?") + " in " + lostHit.year());
                    p.put("missingWord", true); p.put("form", "[" + t + "?]"); bad = true; surface = (surface == null ? "" : surface) + "[" + t + "?]"; gl.add(t); continue;
                }
                Map<String, Object> w = c.deref(w0);
                if (w == null) {
                    gap(p, "'" + w0.get("gloss") + "' points to a word that doesn't exist: " + w0.get("form"));
                    p.put("form", "[" + t + "?]"); bad = true; surface = (surface == null ? "" : surface) + "[" + t + "?]"; gl.add(t); continue;
                }
                w = asUsed(w0, w);
                long wid = Db.num(w.get("id"));
                p.put("word_id", Db.num(w0.get("id")));
                if (w != w0) p.put("note", "'" + w0.get("gloss") + "' = see '" + w.get("gloss") + "'");
                if (h.note() != null) p.put("note", h.note());
                String form, glossLabel = null;
                if (h.label() == null) {
                    form = formAtYear(c, wid, (String) w.get("form"), ((Number) w.get("year")).intValue(), year);
                } else {
                    c.lastDerive = null;
                    Res r = labelled(c, w, h.label(), year);
                    if (c.lastDerive != null) p.put("derive", c.lastDerive);
                    if (r.note() != null) p.put("note", p.containsKey("note") ? p.get("note") + "; " + r.note() : r.note());
                    if (r.reason() != null) {
                        gap(p, r.reason());
                        p.put("form", "[" + t + "?]"); bad = true; surface = (surface == null ? "" : surface) + "[" + t + "?]"; gl.add(t); continue;
                    }
                    form = r.form();
                    glossLabel = r.glossLabel();
                }
                if (form == null) {
                    if (!p.containsKey("reason")) { gap(p, "'" + w.get("gloss") + "' is not in " + access.language(c.langId).get("name") + " (coined after the split)"); p.put("missingWord", true); }
                    p.put("form", "[" + t + "?]"); bad = true; surface = (surface == null ? "" : surface) + "[" + t + "?]"; gl.add(t); continue;
                }
                p.put("ok", true);
                p.put("form", form);
                p.put("gloss", glossLabel == null ? w0.get("gloss") : w0.get("gloss") + glossLabel);
                gl.add(p.get("gloss").toString());
                surface = surface == null ? form : FormMath.attach(surface, "suffix", form, true, c.vowels);
            }
            if (bad) gaps++;
            Map<String, Object> word = new LinkedHashMap<>();
            word.put("surface", surface == null ? "" : surface);
            word.put("gloss", String.join("-", gl.stream().filter(x -> !x.isEmpty()).toList()));
            word.put("parts", parts);
            word.put("ok", !bad);
            words.add(word);
            surfaces.add(word.get("surface").toString());
            glosses.add(word.get("gloss").toString());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("words", words);
        out.put("surface", String.join(" ", surfaces));
        out.put("gloss", String.join(" ", glosses));
        out.put("gaps", gaps);
        return out;
    }

    // ---------------- missing words ----------------

    /** A year after anything a language will have: "does the language ever get a word for this?". */
    private static final int ANY_YEAR = 1_000_000;

    /** Is the sentence builder's gap for this part a missing word (not a missing form)? */
    /** The meaning a builder part needs but the language lacks, or null if the part is fine or only lacks a form. */
    static String gapMeaning(Map<String, Object> p) {
        if (!Boolean.FALSE.equals(p.get("ok")) || !(Boolean.TRUE.equals(p.get("missingWord")) || missingWord((String) p.get("reason")))) return null;
        String m = ID.matcher(p.get("input").toString()).replaceAll("").trim();
        return m.isEmpty() ? null : m;
    }

    private static boolean missingWord(String reason) {
        return reason != null && (reason.equals("no word with that meaning") || reason.contains("(coined after the split)")
                || reason.contains("points to a word that doesn't exist"));
    }

    /**
     * For each meaning, the word this language uses for it (its own or inherited, any year) as
     * {id, gloss, form}, or no entry if it has none. Same lookup as the sentence builder.
     */
    public Map<String, Map<String, Object>> wordsFor(long uid, long langId, Collection<String> meanings) {
        access.need(uid, langId, Access.VIEWER);
        Map<String, Map<String, Object>> out = new HashMap<>();
        if (meanings.isEmpty()) return out;
        Ctx c = new Ctx(langId);
        for (String m : meanings) {
            if (m == null || m.isBlank() || m.contains("(") || m.contains(")")) continue;
            Map<String, Object> built = build(c, "(" + m.trim() + ")", ANY_YEAR);
            if (((Number) built.get("gaps")).intValue() > 0) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> part = ((List<Map<String, Object>>) ((List<Map<String, Object>>) built.get("words")).get(0).get("parts")).get(0);
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("id", part.get("word_id"));
            w.put("gloss", part.get("gloss"));
            w.put("form", built.get("surface"));
            out.put(m, w);
        }
        return out;
    }

    /**
     * Meanings the saved sentences use that this language has no word for, each with why and which
     * sentences need it: [{meaning, reason, sentences: [{id, translation, source, year}]}].
     */
    public List<Map<String, Object>> sentenceGaps(long uid, long langId) {
        Map<String, Map<String, Object>> byMeaning = new LinkedHashMap<>();
        for (Map<String, Object> s : list(uid, langId)) {
            @SuppressWarnings("unchecked") Map<String, Object> built = (Map<String, Object>) s.get("built");
            @SuppressWarnings("unchecked") List<Map<String, Object>> words = (List<Map<String, Object>>) built.get("words");
            for (Map<String, Object> word : words) {
                @SuppressWarnings("unchecked") List<Map<String, Object>> parts = (List<Map<String, Object>>) word.get("parts");
                for (Map<String, Object> p : parts) {
                    if (!Boolean.FALSE.equals(p.get("ok")) || !(Boolean.TRUE.equals(p.get("missingWord")) || missingWord((String) p.get("reason")))) continue;
                    String meaning = ID.matcher(p.get("input").toString()).replaceAll("").trim();
                    if (meaning.isEmpty()) continue;
                    Map<String, Object> g = byMeaning.computeIfAbsent(meaning.toLowerCase(), k -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("meaning", meaning);
                        m.put("reason", p.get("reason"));
                        m.put("sentences", new ArrayList<Map<String, Object>>());
                        return m;
                    });
                    @SuppressWarnings("unchecked") List<Map<String, Object>> used = (List<Map<String, Object>>) g.get("sentences");
                    if (used.stream().noneMatch(x -> x.get("id").equals(s.get("id")))) {
                        Map<String, Object> ref = new LinkedHashMap<>();
                        ref.put("id", s.get("id"));
                        ref.put("translation", s.get("translation"));
                        ref.put("source", s.get("source"));
                        ref.put("year", s.get("year"));
                        used.add(ref);
                    }
                }
            }
        }
        return new ArrayList<>(byMeaning.values());
    }
}
