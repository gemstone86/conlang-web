package com.conlangs.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RuleInsightsTest {
    private static Evolver.Row row(int year, String form, String source, String rule) {
        return new Evolver.Row(1, "L", year, form, source, rule);
    }

    private static RuleInsights.Run run(long id, String gloss, Evolver.Row... rows) {
        return new RuleInsights.Run(id, gloss, rows[0].year(), List.of(rows));
    }

    @Test
    void literalSounds() {
        assertEquals(List.of((int) 'm', (int) 'a'), RuleInsights.literalSounds("m{V}a"));
        assertEquals(List.of((int) 't'), RuleInsights.literalSounds("(?<=[aeiou])t#"));
    }

    @Test
    void whyUnused() {
        List<RuleInsights.Run> runs = List.of(
                run(1, "a", row(0, "mata", "ENTRY", null), row(500, "nata", "RULE", "m > n")),
                run(2, "b", row(0, "pika", "ENTRY", null)));
        Map<String, String> why = RuleInsights.whyUnused(List.of(
                new RuleInsights.Rule(1, -3000, "early", "m", "w"),
                new RuleInsights.Rule(2, 800, "m again", "m", "b"),
                new RuleInsights.Rule(3, 800, "z", "z", "s"),
                new RuleInsights.Rule(4, 800, "context", "ka#", "ke")), runs, Map.of(), "L");
        assertTrue(why.get("-3000|early").contains("No word exists"), why.toString());
        assertTrue(why.get("800|m again").contains("No word has 'm'") && why.get("800|m again").contains("m > n"), why.toString());
        assertTrue(why.get("800|z").contains("no word in L has it at any time"), why.toString());
    }

    @Test
    void returningSounds() {
        // m is lost from every word in 500, and comes back in 900 from a b
        List<RuleInsights.Run> runs = List.of(
                run(1, "a", row(0, "mata", "ENTRY", null), row(500, "nata", "RULE", "m > n")),
                run(2, "b", row(0, "baba", "ENTRY", null), row(900, "mama", "RULE", "b > m")));
        List<String> r = RuleInsights.returningSounds(runs);
        assertEquals(1, r.size(), r.toString());
        assertTrue(r.get(0).contains("'m' comes back with 900: b > m") && r.get(0).contains("500: m > n"), r.get(0));
        // a sound still in other words is not "back"
        assertTrue(RuleInsights.returningSounds(List.of(run(1, "a", row(0, "mata", "ENTRY", null), row(500, "nata", "RULE", "m > n")),
                run(2, "b", row(0, "mama", "ENTRY", null)), run(3, "c", row(0, "baba", "ENTRY", null), row(900, "mama", "RULE", "b > m")))).isEmpty());
    }

    @Test
    void overloadCountsMeaningsOnceAndFindsVowelless() {
        List<RuleInsights.Run> runs = List.of(
                run(1, "plural", row(0, "tak", "ENTRY", null), row(150, "tk", "RULE", "a >")),
                run(2, "(plural)", row(0, "tak", "ENTRY", null), row(150, "tk", "RULE", "a >")),
                run(3, "stone", row(0, "tik", "ENTRY", null), row(150, "tk", "RULE", "i >")),
                run(4, "water", row(0, "tuk", "ENTRY", null), row(150, "tk", "RULE", "u >")));
        List<String> o = RuleInsights.overload(runs, "aeiou", 200);
        assertEquals(1, o.size(), o.toString());
        assertTrue(o.get(0).startsWith("Year 200: 3 meanings on 1 forms") && o.get(0).contains("with 3") && o.get(0).contains("4 without a vowel") == false
                || o.get(0).contains("1 without a vowel"), o.get(0));
    }

    @Test
    void handWrittenClasses() {
        List<String> r = RuleInsights.handWrittenClasses(List.of(
                new RuleInsights.Rule(1, 100, "a", "[aeiouyöä]t", "d"),
                new RuleInsights.Rule(2, 100, "b", "{V}t", "d"),
                new RuleInsights.Rule(3, 100, "c", "[ae]t", "d")), Map.of("V", "aeiouy"));
        assertEquals(1, r.size(), r.toString());
        assertTrue(r.get(0).contains("{V} plus ö ä") && r.get(0).contains("Use {V}"), r.get(0));
    }
}
