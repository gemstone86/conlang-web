package com.conlangs.web;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * The Check tab: things in a language that are probably mistakes or loose ends, in one list per kind. Each item has a
 * text and, where it helps, the word it's about (word_id) so the page can open it.
 */
@Service
public class ProofreadService {
    private final Db db;
    private final Access access;
    private final DictService dict;
    private final SentenceService sentences;
    private final MissingService missing;

    private final FormGenerator formGen;

    public ProofreadService(Db db, Access access, DictService dict, SentenceService sentences, MissingService missing, FormGenerator formGen) {
        this.formGen = formGen;
        this.db = db;
        this.access = access;
        this.dict = dict;
        this.sentences = sentences;
        this.missing = missing;
    }

    private static Map<String, Object> item(String text, Object wordId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        if (wordId != null) m.put("word_id", wordId);
        return m;
    }

    private static Map<String, Object> check(String key, String title, String help, List<Map<String, Object>> items) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("key", key);
        c.put("title", title);
        c.put("help", help);
        c.put("count", items.size());
        c.put("items", items.size() > 300 ? items.subList(0, 300) : items);
        return c;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> report(long uid, long langId) {
        Map<String, Object> lang = access.need(uid, langId, Access.VIEWER);
        String name = (String) lang.get("name");
        List<Map<String, Object>> words = dict.words(uid, langId);
        List<Map<String, Object>> checks = new ArrayList<>();

        // 1. the dictionary's own warnings: no year, empty form, sound-change errors, broken references and loans
        List<Map<String, Object>> problems = new ArrayList<>();
        for (Map<String, Object> w : words) {
            if (Boolean.TRUE.equals(w.get("inherited"))) continue;   // shown in the language it belongs to
            for (Object p : (List<Object>) w.getOrDefault("problems", List.of()))
                problems.add(item("'" + w.get("gloss") + "' (" + w.get("form") + "): " + p, w.get("id")));
        }
        checks.add(check("problems", "Word problems", "Words with no year, an empty form, a sound change that fails on them, or a reference or loan to a word that's gone.", problems));

        // 2. homophones now: different words that end up with the same form in this language
        Map<String, List<Map<String, Object>>> byForm = new LinkedHashMap<>();
        for (Map<String, Object> w : words) {
            if (w.get("lost_year") != null || w.get("ref_to") != null) continue;
            Object latest = ((Map<String, Object>) w.getOrDefault("latest", Map.of())).get(name);
            String f = latest == null ? (String) w.get("form") : latest.toString();
            if (f == null || f.isBlank() || Evolver.isLiteral(f)) continue;
            byForm.computeIfAbsent(f.trim().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(w);
        }
        List<Map<String, Object>> homophones = new ArrayList<>();
        List<Map<String, Object>> duplicates = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : byForm.entrySet()) {
            if (e.getValue().size() < 2) continue;
            // the same meaning written two ways ("plural" and "(plural)") is a duplicate, not a merger of two meanings
            Map<String, List<Map<String, Object>>> byMeaning = new LinkedHashMap<>();
            for (Map<String, Object> w : e.getValue()) byMeaning.computeIfAbsent(RuleInsights.norm((String) w.get("gloss")), k -> new ArrayList<>()).add(w);
            if (byMeaning.size() == 1) {
                List<String> gl = new ArrayList<>();
                for (Map<String, Object> w : e.getValue()) gl.add("'" + w.get("gloss") + "' #" + w.get("id"));
                duplicates.add(item(e.getKey() + ": " + String.join(" and ", gl), e.getValue().get(0).get("id")));
                continue;
            }
            List<String> gl = new ArrayList<>();
            for (List<Map<String, Object>> same : byMeaning.values()) {
                Map<String, Object> w = same.get(0);
                gl.add("'" + w.get("gloss") + "'" + (same.size() > 1 ? " (x" + same.size() + ")" : "") + (Boolean.TRUE.equals(w.get("inherited")) ? " (from " + w.get("origin_lang") + ")" : ""));
            }
            homophones.add(item(e.getKey() + ": " + String.join(", ", gl), e.getValue().get(0).get("id")));
        }
        checks.add(check("homophones", "Words that sound the same", "Different meanings with the same form today in " + name + ". Sometimes wanted; often a sound change merged them. Words that are the same meaning written twice are listed under Probable duplicates instead.", homophones));
        checks.add(check("duplicates", "Probable duplicates", "Words with the same form whose meanings are the same apart from spaces, brackets and capitals (\"plural\" and \"(plural)\"). Probably one word entered twice.", duplicates));

        // 3. sound changes of this language that change no word (or word form) passing through it
        Evolver ev = dict.evolverFor(Db.num(lang.get("world_id")), null);
        List<Long> path = new ArrayList<>(access.ancestors(langId));
        java.util.Collections.reverse(path);
        path.add(langId);
        Set<Long> only = new HashSet<>(path);
        Set<String> used = new HashSet<>();
        List<RuleInsights.Run> runs = new ArrayList<>();
        for (long src : path) {
            if (src != langId && access.level(uid, src) < Access.VIEWER) continue;
            // the stored forms, and the ones the rules give without being stored
            Map<Long, Set<String>> have = new HashMap<>();
            for (Map<String, Object> f : db.rows("select f.word_id, f.label, f.form, f.level_year, f.level_form, coalesce(f.year, w.year) as year from word_forms f join words w on w.id=f.word_id where w.language_id=?", src)) {
                have.computeIfAbsent(Db.num(f.get("word_id")), k -> new HashSet<>()).add(String.valueOf(f.get("label")).toLowerCase());
                collect(ev.evolve(src, (String) f.get("form"), ((Number) f.get("year")).intValue(), FormMath.level(f, src), only), langId, used);
            }
            FormGenerator.Ctx fc = formGen.prepare(src, ev);
            for (Map<String, Object> w : db.rows("select id, gloss, pos, form, year from words where language_id=?", src)) {
                List<Evolver.Row> rows = ev.evolve(src, (String) w.get("form"), ((Number) w.get("year")).intValue(), List.of(), only);
                collect(rows, langId, used);
                List<Evolver.Row> mine = new ArrayList<>();
                for (Evolver.Row rr : rows) if (rr.langId() == langId) mine.add(rr);
                if (!mine.isEmpty() && !Evolver.isLiteral((String) w.get("form"))) runs.add(new RuleInsights.Run(Db.num(w.get("id")), String.valueOf(w.get("gloss")), mine.get(0).year(), mine));
                if (fc.hasRules()) for (Map<String, Object> f : formGen.virtualFor(fc, w, rows, have.getOrDefault(Db.num(w.get("id")), Set.of())))
                    collect(ev.evolve(src, (String) f.get("form"), f.get("year") == null ? ((Number) w.get("year")).intValue() : ((Number) f.get("year")).intValue(), List.of(), only), langId, used);
            }
        }
        Map<Long, Map<String, String>> off = RuleTags.effectiveOff(db, Db.num(lang.get("world_id")));
        Map<String, String> classes = new LinkedHashMap<>();
        for (long l : path) classes.putAll(Patterns.parseClasses((String) access.language(l).get("classes")));
        List<RuleInsights.Rule> liveRules = new ArrayList<>(), unusedRules = new ArrayList<>();
        int lastYear = 0;
        for (Map<String, Object> r : db.rows("select * from rules where language_id=? order by year, ord, id", langId)) {
            lastYear = Math.max(lastYear, ((Number) r.get("year")).intValue());
            if (RuleTags.offTag((String) r.get("tags"), off.getOrDefault(langId, Map.of())) != null) continue;   // switched off on purpose
            String label = r.get("name") == null || r.get("name").toString().isBlank() ? r.get("pattern") + " > " + r.get("replacement") : r.get("name").toString();
            RuleInsights.Rule ri = new RuleInsights.Rule(Db.num(r.get("id")), ((Number) r.get("year")).intValue(), label, String.valueOf(r.get("pattern")), r.get("replacement") == null ? "" : r.get("replacement").toString());
            liveRules.add(ri);
            if (!used.contains(ri.year() + "|" + label)) unusedRules.add(ri);
        }
        Map<String, String> whyNot = RuleInsights.whyUnused(unusedRules, runs, classes, name);
        List<Map<String, Object>> unused = new ArrayList<>();
        for (RuleInsights.Rule r : unusedRules)
            unused.add(item(r.year() + ": " + r.label() + "  (" + r.pattern() + " > " + r.replacement() + ")  Why: " + whyNot.getOrDefault(r.year() + "|" + r.label(), "not found."), null));
        checks.add(check("unused", "Sound changes that change nothing", "Sound changes of " + name + " that don't change any word or word form passing through it, with the likely reason: no word exists yet, no word has the sound, an earlier change took it away, or it only occurs in other surroundings.", unused));

        List<Map<String, Object>> back = new ArrayList<>();
        for (String t : RuleInsights.returningSounds(runs)) back.add(item(t, null));
        checks.add(check("returning", "Sounds that come back", "A sound that no word in " + name + " had any more, which a later sound change puts back. Sometimes intended (a new sound from a merger or a loan); often a rule that is too wide or in the wrong place.", back));

        String vowelClass = classes.get("V");
        List<Map<String, Object>> crowded = new ArrayList<>();
        for (String t : RuleInsights.overload(runs, vowelClass == null || vowelClass.isBlank() ? "aeiouyäöüáéíóúàèìòùâêîôûāēīōūɑɛɪɔʊəæ" : vowelClass, lastYear)) crowded.add(item(t, null));
        checks.add(check("overload", "Meanings per form and words without vowels, by century", "How many meanings share a form in " + name + " at each century (duplicates counted once), and how many words have no vowel. Only centuries where a form carries 3 or more meanings, a word has no vowel, or the average is above 1.3 are listed. Rising numbers mean the sound changes are wearing words down too far.", crowded));

        List<Map<String, Object>> byHand = new ArrayList<>();
        for (String t : RuleInsights.handWrittenClasses(liveRules, classes)) byHand.add(item(t, null));
        checks.add(check("classes", "Sound classes written out by hand", "Sound changes that list the sounds of a class in brackets instead of using the class name. They won't follow if the class changes.", byHand));

        // 4. sounds in today's forms that aren't on the Sounds tab
        List<Map<String, Object>> phonemes = db.rows("select symbol from phonemes where language_id=?", langId);
        List<Map<String, Object>> unknown = new ArrayList<>();
        if (!phonemes.isEmpty()) {
            Set<String> symbols = new HashSet<>(), multi = new HashSet<>();
            for (Map<String, Object> p : phonemes) {
                String sy = p.get("symbol").toString().trim().toLowerCase(Locale.ROOT);
                symbols.add(sy);
                if (sy.codePointCount(0, sy.length()) > 1) multi.add(sy);
            }
            Map<String, List<String>> where = new LinkedHashMap<>();
            Map<String, Object> firstWord = new HashMap<>();
            for (Map<String, Object> w : words) {
                if (w.get("lost_year") != null || w.get("ref_to") != null) continue;
                Object latest = ((Map<String, Object>) w.getOrDefault("latest", Map.of())).get(name);
                String f = latest == null ? (String) w.get("form") : latest.toString();
                if (f == null || Evolver.isLiteral(f)) continue;
                for (String g : InventoryBuilder.segment(f, multi)) {
                    if (symbols.contains(g) || g.codePoints().allMatch(cp -> symbols.contains(new String(Character.toChars(cp))))) continue;
                    List<String> l = where.computeIfAbsent(g, k -> new ArrayList<>());
                    if (l.size() < 5) l.add("'" + w.get("gloss") + "' " + f);
                    firstWord.putIfAbsent(g, w.get("id"));
                }
            }
            for (Map.Entry<String, List<String>> e : where.entrySet())
                unknown.add(item(e.getKey() + ": " + String.join(", ", e.getValue()), firstWord.get(e.getKey())));
        }
        if (phonemes.isEmpty() && !words.isEmpty() && access.level(uid, langId) >= Access.EDITOR) {
            Map<String, Object> fill = item("The Sounds tab is empty, so the sound checks can't run. It can be filled in from the words.", null);
            fill.put("action", "autoSounds");
            unknown.add(fill);
        }
        checks.add(check("sounds", "Sounds missing from the Sounds tab", phonemes.isEmpty()
                ? "The Sounds tab is empty, so this can't be checked yet."
                : "Sounds in today's forms that aren't on the Sounds tab: either add them there or a sound change produces something unplanned.", unknown));

        // 5. saved sentences that can't be built fully
        List<Map<String, Object>> gaps = new ArrayList<>();
        for (Map<String, Object> s : sentences.list(uid, langId)) {
            Map<String, Object> built = (Map<String, Object>) s.get("built");
            if (((Number) built.get("gaps")).intValue() == 0) continue;
            List<String> why = new ArrayList<>();
            for (Map<String, Object> w : (List<Map<String, Object>>) built.get("words"))
                for (Map<String, Object> p : (List<Map<String, Object>>) w.get("parts"))
                    if (Boolean.FALSE.equals(p.get("ok"))) why.add(p.get("input") + ": " + p.get("reason"));
            gaps.add(item("#" + s.get("id") + " " + (s.get("translation") == null ? s.get("source") : s.get("translation")) + " (" + s.get("year") + "). " + String.join("; ", why), null));
        }
        checks.add(check("sentences", "Sentences with gaps", "Saved sentences where a word or form can't be found for their year.", gaps));

        // 6. loose ends: open missing words, the family tree
        List<Map<String, Object>> loose = new ArrayList<>();
        Map<String, Object> m = missing.list(uid, langId);
        long open = ((List<Map<String, Object>>) m.get("entries")).stream().filter(e -> e.get("word") == null).count();
        if (open > 0) loose.add(item(open + " meaning" + (open == 1 ? " is" : "s are") + " marked as missing (Missing words tab).", null));
        int needed = ((List<?>) m.get("fromSentences")).size();
        if (needed > 0) loose.add(item(needed + " meaning" + (needed == 1 ? " is" : "s are") + " needed by sentences but has no word.", null));
        for (Object p : (List<Object>) dict.treeCheck(uid, langId).get("problems")) loose.add(item(p.toString(), null));
        if (access.level(uid, langId) >= Access.OWNER) {
            long pending = db.count("select count(*) from changes where language_id=? and status='PENDING'", langId);
            if (pending > 0) loose.add(item(pending + " change" + (pending == 1 ? " waits" : "s wait") + " for your approval (Changes tab).", null));
        }
        checks.add(check("loose", "Loose ends", "Things waiting to be done.", loose));

        int total = 0;
        for (Map<String, Object> c : checks) total += (int) c.get("count");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("language", name);
        out.put("words", words.size());
        out.put("total", total);
        out.put("checks", checks);
        return out;
    }

    private static void collect(List<Evolver.Row> rows, long langId, Set<String> used) {
        for (Evolver.Row r : rows) if (r.langId() == langId && r.source().equals("RULE")) used.add(r.year() + "|" + r.rule());
    }
}
