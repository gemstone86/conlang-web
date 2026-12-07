package com.timewar.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A quick opponent: it buys agents when it can, plays its cards, places agents where power is cheap to win, gathers power
 * until it holds 5 on a battlefield, removes rivals' power when a battlefield is full, and ends its turn when nothing is left.
 */
public final class Bot {
    private Bot() {}

    /** The next action for {@code seat}, whose turn it is. */
    public static Map<String, Object> next(Game g, int seat) {
        // 1. spend gold on another agent (keep the army growing, up to the limit)
        long mine = g.agents().stream().filter(a -> a.owner == seat).count();
        int cost = g.buyCost(seat);
        if (cost > 0 && g.gold(seat) >= cost) return Map.of("type", "buy", "era", leastUsedEra(g, seat));
        // 2. play a card it can afford
        for (String id : g.hand(seat)) {
            Data.Card c = Data.PLAYER_CARDS.stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
            if (g.gold(seat) < c.cost()) continue;
            Map<String, Object> m = new HashMap<>();
            m.put("type", "play");
            m.put("card", id);
            if (id.equals("timeline") || id.equals("trade_centre") || id.equals("holy_place")) {
                int[] best = bestCell(g, seat, id.equals("timeline") ? -1 : -2);
                if (best == null) continue;
                m.put("nation", new ArrayList<>(Data.NATIONS.keySet()).get(best[0]));
                m.put("era", best[1]);
            }
            return m;
        }
        // 3. agents
        for (Game.Agent a : g.agents()) {
            if (a.owner != seat || a.acted) continue;
            if (a.at == null) {
                int[] cell = placeCell(g, seat, a.era);
                if (cell == null) continue;
                return Map.of("type", "place", "agent", a.id, "era", a.era, "nation", new ArrayList<>(Data.NATIONS.keySet()).get(cell[0]));
            }
            int own = g.debugPower(a.at, a.era, seat), neutral = g.debugNeutral(a.at, a.era);
            int total = neutral;
            int richest = -1, richestV = 0;
            for (int p = 0; p < g.playerCount; p++) {
                total += g.debugPower(a.at, a.era, p);
                if (p != seat && g.debugPower(a.at, a.era, p) > richestV) {
                    richestV = g.debugPower(a.at, a.era, p);
                    richest = p;
                }
            }
            if (own >= 5) {                                           // held: one agent stays on guard, the others go on
                final String here = a.at;
                final int era = a.era;
                long guards = g.agents().stream().filter(x -> x.owner == seat && here.equals(x.at) && x.era == era).count();
                if (guards > 1) {
                    String best = null;
                    double bs = -1e9;
                    for (String n : g.adjacent(a.at, a.era)) {
                        double sc = score(g, seat, n, a.era);
                        if (sc > bs) {
                            bs = sc;
                            best = n;
                        }
                    }
                    if (best != null) return Map.of("type", "move", "agent", a.id, "nation", best);
                }
                continue;
            }
            if (own <= 1 && neutral + richestV >= 5) {                 // a hopeless fight: go to a better neighbour
                String best = null;
                double bs = score(g, seat, a.at, a.era) + 3;
                for (String n : g.adjacent(a.at, a.era)) {
                    double sc = score(g, seat, n, a.era);
                    if (sc > bs) {
                        bs = sc;
                        best = n;
                    }
                }
                if (best != null) return Map.of("type", "move", "agent", a.id, "nation", best);
            }
            if (g.canGather(a.at, a.era, seat)) return Map.of("type", "gather", "agent", a.id);
            if (richest >= 0 && g.canRemove(a.at, a.era, richest)) return Map.of("type", "remove", "agent", a.id, "target", richest);
            if (g.canRemove(a.at, a.era, -1)) return Map.of("type", "remove", "agent", a.id, "target", "neutral");
            for (String n : g.adjacent(a.at, a.era)) return Map.of("type", "move", "agent", a.id, "nation", n);
            continue;
        }
        return Map.of("type", "end");
    }

    /** How good a battlefield is for this seat: own power and own agents there count, rivals' and neutral power cost. */
    static double score(Game g, int seat, String n, int e) {
        int own = g.debugPower(n, e, seat), neutral = g.debugNeutral(n, e), rivals = 0, total = neutral;
        for (int p = 0; p < g.playerCount; p++) {
            total += g.debugPower(n, e, p);
            if (p != seat) rivals += g.debugPower(n, e, p);
        }
        long mine = g.agents().stream().filter(a -> a.owner == seat && n.equals(a.at) && a.era == e).count();
        return own * 3.0 + mine * 2.5 - rivals * 2.0 - neutral * 1.5 + (total >= Game.CAP ? -2 : 0);
    }

    private static int leastUsedEra(Game g, int seat) {
        int[] n = new int[3];
        for (Game.Agent a : g.agents()) if (a.owner == seat) n[a.era]++;
        int best = 0;
        for (int e = 1; e < 3; e++) if (n[e] < n[best]) best = e;
        return best;
    }

    /** Where to put a reserve agent: a battlefield it already has power on, else one that is easy to win. */
    private static int[] placeCell(Game g, int seat, int era) {
        return bestCell(g, seat, era);
    }

    /** Best battlefield index {nation, era}; {@code era} -1 means any era. Prefers own power and a low total. */
    private static int[] bestCell(Game g, int seat, int era) {
        int bi = 0, be = era < 0 ? 0 : era;
        double best = -1e9;
        boolean found = false;
        int i = 0;
        for (String n : Data.NATIONS.keySet()) {
            for (int e = 0; e < 3; e++) {
                if (era >= 0 && e != era) continue;
                if (era == -2 && g.hasPlaceCard(n, e)) continue;
                int own = g.debugPower(n, e, seat), total = g.debugNeutral(n, e);
                int rivals = 0;
                for (int p = 0; p < g.playerCount; p++) {
                    total += g.debugPower(n, e, p);
                    if (p != seat) rivals += g.debugPower(n, e, p);
                }
                double score = score(g, seat, n, e);
                if (score > best) {
                    found = true;
                    best = score;
                    bi = i;
                    be = e;
                }
            }
            i++;
        }
        return found ? new int[]{bi, be} : null;
    }
}
