package com.conlangs.web;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads how the words of one language changed through its sound changes (no database, no Spring) and says things
 * the Check tab can't see from the rules alone: why a rule changes nothing, which sounds come back after a rule had
 * removed them, how many meanings share a form in each century, and which rules spell out a class by hand.
 */
final class RuleInsights {
    private RuleInsights() {}

    /** One dictionary word as it passes through the language: its rows in that language (entry or split, then every change). */
    record Run(long id, String gloss, int entryYear, List<Evolver.Row> rows) {
        String formAt(int year) {
            String f = null;
            for (Evolver.Row r : rows) {
                if (r.source().equals("ERROR")) continue;
                if (r.year() <= year) f = r.form(); else break;
            }
            return f;
        }
    }

    record Rule(long id, int year, String label, String pattern, String replacement) {}

    /** Letters and digits only, lower case: "(plural)" and "plural" read the same. */
    static String norm(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        s.codePoints().filter(Character::isLetterOrDigit).forEach(cp -> b.appendCodePoint(Character.toLowerCase(cp)));
        return b.toString();
    }

    private static Set<Integer> letters(String form) {
        Set<Integer> out = new LinkedHashSet<>();
        if (form == null) return out;
        form.toLowerCase(Locale.ROOT).codePoints().filter(Character::isLetter).forEach(out::add);
        return out;
    }

    private static String ch(int cp) { return new String(Character.toChars(cp)); }

    // ------------------------------------------------------------------ why a rule changes nothing

    /** The sounds a pattern spells out (not class names, brackets or regex marks), in order. */
    static List<Integer> literalSounds(String pattern) {
        List<Integer> out = new ArrayList<>();
        int i = 0, n = pattern.length();
        while (i < n) {
            char c = pattern.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == '{') { int e = pattern.indexOf('}', i); i = e < 0 ? n : e + 1; continue; }
            if (c == '[') { int e = pattern.indexOf(']', i); i = e < 0 ? n : e + 1; continue; }
            if (c == '(' && pattern.startsWith("(?", i)) {
                i += 2;
                while (i < n && "<=!:".indexOf(pattern.charAt(i)) >= 0) i++;
                continue;
            }
            int cp = pattern.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetter(cp)) out.add(Character.toLowerCase(cp));
        }
        return out;
    }

    /** Why each unused rule (by year|label) changes nothing, in words. */
    static Map<String, String> whyUnused(List<Rule> unused, List<Run> runs, Map<String, String> classes, String langName) {
        Map<String, String> out = new HashMap<>();
        if (unused.isEmpty()) return out;
        int firstWord = Integer.MAX_VALUE;
        for (Run r : runs) firstWord = Math.min(firstWord, r.entryYear());
        for (Rule rule : unused) {
            String key = rule.year() + "|" + rule.label();
            List<String> stage = new ArrayList<>();
            for (Run r : runs) if (r.entryYear() <= rule.year()) {
                String f = null;
                for (Evolver.Row row : r.rows()) {
                    if (row.source().equals("ERROR")) continue;
                    if (row.year() < rule.year() || f == null) f = row.form();
                }
                if (f != null && !Evolver.isLiteral(f)) stage.add(f);
            }
            if (stage.isEmpty()) {
                out.put(key, runs.isEmpty() ? langName + " has no words yet."
                        : "No word exists in " + langName + " before year " + rule.year() + " (the first is from year " + firstWord + ").");
                continue;
            }
            Pattern p;
            try { p = Patterns.compile(rule.pattern(), classes); }
            catch (IllegalArgumentException e) { out.put(key, "The pattern is not valid: " + e.getMessage()); continue; }
            int matches = 0;
            boolean same = true;
            for (String f : stage) {
                try {
                    if (Patterns.found(p, f)) {
                        matches++;
                        if (!Patterns.apply(p, rule.replacement(), f).equals(f)) same = false;
                    }
                } catch (RuntimeException e) { /* a pattern that is too slow on one word: skip it */ }
            }
            if (matches > 0 && same) {
                out.put(key, "The pattern matches " + matches + " word" + (matches == 1 ? "" : "s") + " at that point, but the replacement gives the same text.");
                continue;
            }
            if (matches > 0) {
                out.put(key, "It matches " + matches + " word" + (matches == 1 ? "" : "s") + " at that point, so another change in the same year probably gets there first.");
                continue;
            }
            String why = null;
            for (int cp : literalSounds(rule.pattern())) {
                boolean present = false;
                for (String f : stage) if (letters(f).contains(cp)) { present = true; break; }
                if (present) continue;
                // had any word the sound earlier? then say which change took it away
                Map<String, Integer> removers = new LinkedHashMap<>();
                boolean ever = false;
                for (Run r : runs) {
                    String prev = null;
                    for (Evolver.Row row : r.rows()) {
                        if (row.source().equals("ERROR")) continue;
                        if (row.year() >= rule.year() && prev != null) break;
                        if (letters(row.form()).contains(cp)) ever = true;
                        if (prev != null && letters(prev).contains(cp) && !letters(row.form()).contains(cp) && row.rule() != null)
                            removers.merge(row.year() + ": " + row.rule(), 1, Integer::sum);
                        prev = row.form();
                    }
                }
                why = "No word has '" + ch(cp) + "' before year " + rule.year() + " (" + stage.size() + " word" + (stage.size() == 1 ? "" : "s") + " looked at)";
                if (ever && !removers.isEmpty()) {
                    String top = removers.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
                    why += "; words had it earlier, but " + top + " took it away.";
                } else if (!ever) why += "; no word in " + langName + " has it at any time.";
                else why += ".";
                break;
            }
            out.put(key, why != null ? why : "The sounds all occur, but never in the order or surroundings the pattern asks for (" + stage.size() + " words looked at).");
        }
        return out;
    }

    // ------------------------------------------------------------------ sounds that come back

    private record Ev(int year, int delta, String rule, String gloss, String prev, String next, boolean entry) {}

    /** Rules that put back a sound which no word had any more (an earlier rule had taken the last one away). */
    static List<String> returningSounds(List<Run> runs) {
        Map<Integer, List<Ev>> byChar = new TreeMap<>();
        for (Run r : runs) {
            String prev = null;
            for (Evolver.Row row : r.rows()) {
                if (row.source().equals("ERROR")) continue;
                String f = row.form();
                if (Evolver.isLiteral(f)) break;
                if (prev == null) {
                    for (int cp : letters(f)) byChar.computeIfAbsent(cp, k -> new ArrayList<>()).add(new Ev(row.year(), 1, null, r.gloss(), null, f, true));
                } else {
                    Set<Integer> a = letters(prev), b = letters(f);
                    for (int cp : a) if (!b.contains(cp)) byChar.computeIfAbsent(cp, k -> new ArrayList<>()).add(new Ev(row.year(), -1, row.rule() == null ? row.source().toLowerCase() : row.rule(), r.gloss(), prev, f, false));
                    for (int cp : b) if (!a.contains(cp)) byChar.computeIfAbsent(cp, k -> new ArrayList<>()).add(new Ev(row.year(), 1, row.rule() == null ? row.source().toLowerCase() : row.rule(), r.gloss(), prev, f, false));
                }
                prev = f;
            }
        }
        // (char, rule, year) -> examples
        Map<String, List<String>> found = new LinkedHashMap<>();
        Map<String, String> head = new HashMap<>();
        for (Map.Entry<Integer, List<Ev>> e : byChar.entrySet()) {
            List<Ev> evs = e.getValue();
            evs.sort((x, y) -> x.year() != y.year() ? Integer.compare(x.year(), y.year()) : Integer.compare(y.delta(), x.delta()));   // within a year, arrivals first
            int count = 0;
            boolean everHad = false;
            String lastRemover = null;
            for (Ev ev : evs) {
                if (ev.delta() > 0) {
                    if (!ev.entry() && count == 0 && everHad) {
                        String k = e.getKey() + "|" + ev.year() + "|" + ev.rule();
                        head.putIfAbsent(k, "'" + ch(e.getKey()) + "' comes back with " + ev.year() + ": " + ev.rule() + "; " + lastRemover);
                        found.computeIfAbsent(k, x -> new ArrayList<>()).add("'" + ev.gloss() + "' " + ev.prev() + " > " + ev.next());
                    }
                    count++;
                    everHad = true;
                } else {
                    count--;
                    if (count == 0) lastRemover = "the last one went with " + ev.year() + ": " + ev.rule();
                }
            }
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : found.entrySet()) {
            List<String> ex = e.getValue();
            out.add(head.get(e.getKey()) + " (" + ex.size() + " word" + (ex.size() == 1 ? "" : "s") + ", e.g. " + String.join(", ", ex.subList(0, Math.min(3, ex.size()))) + ")");
        }
        return out;
    }

    // ------------------------------------------------------------------ meanings per form, vowelless words

    /**
     * For every century (or wider steps for a long history) from the first word on: how many meanings the language has,
     * how many forms, how many forms carry three or more meanings, and how many words have no vowel. Only centuries
     * where something stands out are listed.
     */
    static List<String> overload(List<Run> runs, String vowels, int lastYear) {
        List<String> out = new ArrayList<>();
        if (runs.isEmpty()) return out;
        int first = Integer.MAX_VALUE;
        for (Run r : runs) first = Math.min(first, r.entryYear());
        int step = 100;
        while ((lastYear - first) / step > 40) step *= 2;
        int start = Math.floorDiv(first, step) * step + step;
        Set<Integer> vow = new HashSet<>();
        vowels.codePoints().forEach(vow::add);
        for (int y = start; y <= lastYear + step - 1; y += step) {
            Map<String, Set<String>> meanings = new HashMap<>();
            Set<String> vowelless = new LinkedHashSet<>();
            Set<String> allMeanings = new HashSet<>();
            for (Run r : runs) {
                if (r.entryYear() > y) continue;
                String f = r.formAt(y);
                if (f == null || f.isBlank() || Evolver.isLiteral(f)) continue;
                String g = norm(r.gloss());
                allMeanings.add(g);
                meanings.computeIfAbsent(f.trim().toLowerCase(Locale.ROOT), k -> new HashSet<>()).add(g);
                Set<Integer> l = letters(f);
                if (!l.isEmpty() && l.stream().noneMatch(vow::contains)) vowelless.add(f.trim());
            }
            if (allMeanings.isEmpty()) continue;
            int heavy = 0, most = 0;
            String mostForm = "";
            for (Map.Entry<String, Set<String>> e : meanings.entrySet()) {
                int n = e.getValue().size();
                if (n >= 3) heavy++;
                if (n > most) { most = n; mostForm = e.getKey(); }
            }
            double avg = allMeanings.size() / (double) meanings.size();
            if (heavy == 0 && vowelless.isEmpty() && avg < 1.3) continue;
            StringBuilder sb = new StringBuilder("Year " + y + ": " + allMeanings.size() + " meanings on " + meanings.size() + " forms (" + String.format(Locale.ROOT, "%.2f", avg) + " each)");
            if (heavy > 0) sb.append("; ").append(heavy).append(" form").append(heavy == 1 ? "" : "s").append(" carry 3 or more (most: '").append(mostForm).append("' with ").append(most).append(")");
            if (!vowelless.isEmpty()) sb.append("; ").append(vowelless.size()).append(" without a vowel (e.g. ").append(String.join(", ", new ArrayList<>(vowelless).subList(0, Math.min(4, vowelless.size())))).append(")");
            out.add(sb.toString());
        }
        return out;
    }

    // ------------------------------------------------------------------ classes written out by hand

    private static final Pattern SET = Pattern.compile("(?<!\\\\)\\[(\\^?)([^\\]\\[\\\\]+)\\]");

    /** Rules whose pattern has a [..] list of sounds that is (nearly) a class of the language, such as {V}. */
    static List<String> handWrittenClasses(List<Rule> rules, Map<String, String> classes) {
        List<String> out = new ArrayList<>();
        Map<String, Set<Integer>> sets = new LinkedHashMap<>();
        for (Map.Entry<String, String> c : classes.entrySet()) sets.put(c.getKey(), letters(c.getValue()));
        for (Rule r : rules) {
            Matcher m = SET.matcher(r.pattern());
            while (m.find()) {
                String body = m.group(2);
                if (body.contains("-") || body.contains("&")) continue;   // ranges: leave alone
                Set<Integer> s = letters(body);
                if (s.size() < 3) continue;
                for (Map.Entry<String, Set<Integer>> c : sets.entrySet()) {
                    Set<Integer> cls = c.getValue();
                    if (cls.size() < 3) continue;
                    Set<Integer> both = new HashSet<>(s); both.retainAll(cls);
                    Set<Integer> union = new HashSet<>(s); union.addAll(cls);
                    if (both.size() < 3 || both.size() / (double) union.size() < 0.7) continue;
                    String what;
                    if (s.equals(cls)) what = "is exactly {" + c.getKey() + "}";
                    else {
                        Set<Integer> extra = new LinkedHashSet<>(s); extra.removeAll(cls);
                        Set<Integer> lacks = new LinkedHashSet<>(cls); lacks.removeAll(s);
                        what = "is {" + c.getKey() + "}" + (extra.isEmpty() ? "" : " plus " + join(extra)) + (lacks.isEmpty() ? "" : " without " + join(lacks));
                    }
                    out.add(r.year() + ": " + r.label() + " writes " + m.group(0) + " by hand, which " + what + ". Use {" + c.getKey() + "} so it follows the class if that changes.");
                    break;
                }
            }
        }
        return out;
    }

    private static String join(Set<Integer> cps) {
        List<String> l = new ArrayList<>();
        for (int cp : cps) l.add(ch(cp));
        return String.join(" ", l);
    }
}
