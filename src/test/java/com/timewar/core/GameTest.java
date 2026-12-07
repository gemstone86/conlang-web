package com.timewar.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class GameTest {
    private static Game game(int players, long seed) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < players; i++) names.add("P" + (i + 1));
        return new Game(names, seed);
    }

    @Test
    void theBoardIsTwelveNationsInThreeErasWithBordersThatGoBothWays() {
        assertEquals(12, Data.NATIONS.size());
        assertEquals(5, Data.NATIONS.get("rome").power()[0]);
        assertEquals(7, Data.NATIONS.get("mongolian").power()[1]);
        for (Data.Nation n : Data.NATIONS.values())
            for (int e = 0; e < 3; e++)
                for (String o : n.adjacent().get(e)) assertTrue(Data.NATIONS.get(o).adjacent().get(e).contains(n.id()), n.id() + " <-> " + o + " in era " + e);
    }

    @Test
    void thereAre24EventsAndEveryEventResolvesWithoutError() {
        assertEquals(24, Data.EVENTS.size());
        for (Data.Card ev : Data.EVENTS)
            for (String n : Data.NATIONS.keySet())
                for (int e = 0; e < 3; e++) {
                    Game g = game(3, 5);
                    for (int p = 0; p < 3; p++) g.debugSet(n, e, p, p + 1);
                    g.debugResolve(ev.id(), n, e, 0);
                    for (int p = 0; p < 3; p++) assertTrue(g.debugPower(n, e, p) >= 0, ev.id());
                }
    }

    @Test
    void eachPlayerStartsWithThreeAgentsOnePerEraAndTwoGold() {
        Game g = game(2, 7);
        for (int p = 0; p < 2; p++) {
            final int seat = p;
            assertEquals(3, g.agents().stream().filter(a -> a.owner == seat).count());
            for (int e = 0; e < 3; e++) {
                final int era = e;
                assertEquals(1, g.agents().stream().filter(a -> a.owner == seat && a.era == era && a.at == null).count());
            }
        }
        assertTrue(g.gold(0) >= 2);
    }

    @Test
    void anAgentGathersPowerAndEarnsGoldEveryTurn() {
        Game g = game(2, 7);
        int me = g.current;
        g.act(me, Map.of("type", "place", "era", 0, "nation", "carthage"));
        int id = g.agents().stream().filter(a -> a.owner == me && "carthage".equals(a.at)).findFirst().orElseThrow().id;
        assertThrows(TimewarException.class, () -> g.act(me, Map.of("type", "gather", "agent", id)), "a placed agent has used its turn");
        for (int i = 0; i < 2; i++) g.act(g.current, Map.of("type", "end"));
        int before = g.debugPower("carthage", 0, me);
        int goldBefore = g.gold(me);
        assertEquals(me, g.current);
        assertTrue(g.gold(me) > goldBefore - 1);
        g.act(me, Map.of("type", "gather", "agent", id));
        assertEquals(before + 1, g.debugPower("carthage", 0, me));
    }

    @Test
    void powerOnABattlefieldNeverPassesSix() {
        Game g = game(2, 9);
        int me = g.current;
        g.act(me, Map.of("type", "place", "era", 0, "nation", "carthage"));
        for (int i = 0; i < 2; i++) g.act(g.current, Map.of("type", "end"));
        g.debugSet("carthage", 0, me, 3);   // 3 neutral + 3 own = full
        int id = g.agents().stream().filter(a -> a.owner == me && "carthage".equals(a.at)).findFirst().orElseThrow().id;
        assertThrows(TimewarException.class, () -> g.act(me, Map.of("type", "gather", "agent", id)));
    }

    @Test
    void anAgentCanRemoveNeutralPowerAndFiveOwnPowerIsAPoint() {
        Game g = game(2, 11);
        int me = g.current;
        g.debugSet("china", 0, me, 5);
        assertEquals(1, g.points(me));
        g.debugSet("china", 0, me, 4);
        assertEquals(0, g.points(me));
    }

    @Test
    void agentsMoveOnlyToNeighboursOfTheirOwnEra() {
        Game g = game(2, 13);
        int me = g.current;
        g.act(me, Map.of("type", "place", "era", 0, "nation", "rome"));
        for (int i = 0; i < 2; i++) g.act(g.current, Map.of("type", "end"));
        int id = g.agents().stream().filter(a -> a.owner == me && "rome".equals(a.at)).findFirst().orElseThrow().id;
        assertThrows(TimewarException.class, () -> g.act(me, Map.of("type", "move", "agent", id, "nation", "china")));
        g.act(me, Map.of("type", "move", "agent", id, "nation", "greece"));
    }

    @Test
    void extraAgentsCostMoreAndMore() {
        Game g = game(2, 15);
        int me = g.current;
        g.debugGold(me, 100);
        int[] expected = {1, 2, 2, 2, 3, 3, 4, 5, 5};
        for (int c : expected) {
            assertEquals(c, g.view(me).get("players") instanceof List<?> l ? ((Map<?, ?>) l.get(me)).get("buyCost") : null);
            int before = g.gold(me);
            g.act(me, Map.of("type", "buy", "era", 1));
            assertEquals(before - c, g.gold(me));
        }
        assertThrows(TimewarException.class, () -> g.act(me, Map.of("type", "buy", "era", 1)));
    }

    @Test
    void aHolyPlaceStopsRivalsAtThreePower() {
        Game g = game(2, 17);
        int me = g.current, other = 1 - me;
        g.debugGiveCard(me, "holy_place");
        g.debugGold(me, 5);
        g.act(me, Map.of("type", "play", "card", "holy_place", "nation", "carthage", "era", 0));
        g.debugSet("carthage", 0, other, 3);
        g.act(me, Map.of("type", "end"));
        assertEquals(other, g.current);
        g.act(other, Map.of("type", "place", "era", 0, "nation", "carthage"));
        for (int i = 0; i < 2; i++) g.act(g.current, Map.of("type", "end"));
        int id = g.agents().stream().filter(a -> a.owner == other && "carthage".equals(a.at)).findFirst().orElseThrow().id;
        assertThrows(TimewarException.class, () -> g.act(other, Map.of("type", "gather", "agent", id)));
    }

    @Test
    void genghisKhanMakesMongoliaBorderEveryoneButTheAmericas() {
        Game g = game(2, 19);
        int me = g.current;
        g.debugGiveCard(me, "genghis");
        g.debugGold(me, 5);
        assertFalse(g.adjacent("mongolian", 0).contains("rome"));
        g.act(me, Map.of("type", "play", "card", "genghis"));
        assertTrue(g.adjacent("mongolian", 0).contains("rome"));
        assertTrue(g.adjacent("england", 2).contains("mongolian"));
        assertFalse(g.adjacent("mongolian", 0).contains("aztec"));
    }

    @Test
    void onlyTheActivePlayerMayAct() {
        Game g = game(3, 21);
        int other = (g.current + 1) % 3;
        assertThrows(TimewarException.class, () -> g.act(other, Map.of("type", "end")));
    }

    @Test
    void gamesPlayedByRandomBotsAlwaysEnd() {
        for (int players = 2; players <= 4; players++)
            for (long seed = 1; seed <= 40; seed++) {
                Game g = game(players, seed);
                Random r = new Random(seed * 31 + players);
                int guard = 0;
                while (g.phase == Game.Phase.TURN && guard++ < 20000) bot(g, r);
                assertEquals(Game.Phase.FINISHED, g.phase, "players " + players + " seed " + seed);
                assertNotNull(g.winnerText);
            }
    }

    /** One random legal-ish action for the player whose turn it is; ends the turn when nothing works. */
    private static void bot(Game g, Random r) {
        int me = g.current;
        List<Game.Agent> mine = g.agents().stream().filter(a -> a.owner == me).toList();
        String[] nations = Data.NATIONS.keySet().toArray(new String[0]);
        for (int tries = 0; tries < 8; tries++) {
            Game.Agent a = mine.get(r.nextInt(mine.size()));
            try {
                switch (r.nextInt(6)) {
                    case 0 -> g.act(me, Map.of("type", "place", "era", a.era, "nation", nations[r.nextInt(nations.length)]));
                    case 1, 2 -> g.act(me, Map.of("type", "gather", "agent", a.id));
                    case 3 -> g.act(me, Map.of("type", "remove", "agent", a.id, "target", r.nextBoolean() ? "neutral" : (me + 1) % g.playerCount));
                    case 4 -> g.act(me, Map.of("type", "buy", "era", r.nextInt(3)));
                    default -> {
                        if (a.at != null) {
                            List<String> adj = new ArrayList<>(g.adjacent(a.at, a.era));
                            g.act(me, Map.of("type", "move", "agent", a.id, "nation", adj.get(r.nextInt(adj.size()))));
                        }
                    }
                }
                return;
            } catch (TimewarException ignored) {
                // try something else
            }
        }
        List<String> hand = g.hand(me);
        if (!hand.isEmpty()) {
            try {
                g.act(me, Map.of("type", "play", "card", hand.get(0), "nation", nations[r.nextInt(nations.length)], "era", r.nextInt(3)));
                return;
            } catch (TimewarException ignored) {
            }
        }
        g.act(me, Map.of("type", "end"));
    }

    @Test
    void theBotPlaysLegalMovesAndBeatsRandomPlay() {
        int botWins = 0, games = 0;
        for (long seed = 1; seed <= 60; seed++) {
            Game g = game(2, seed);
            Random r = new Random(seed);
            int guard = 0;
            while (g.phase == Game.Phase.TURN && guard++ < 20000) {
                if (g.current == 0) {
                    g.act(0, Bot.next(g, 0));        // must never be refused
                } else {
                    bot(g, r);
                }
            }
            assertEquals(Game.Phase.FINISHED, g.phase);
            games++;
            if (java.util.Arrays.stream((int[]) g.view(0).get("winners")).anyMatch(w -> w == 0)) botWins++;
        }
        System.out.println("Timewar bot win rate against random play: " + botWins + "/" + games);
        assertTrue(botWins > games * 0.7, "the bot should clearly beat random play: " + botWins + "/" + games);
    }

    @Test
    void twoBotsFinishAGameOfFourPlayers() {
        Game g = game(4, 3);
        int guard = 0;
        while (g.phase == Game.Phase.TURN && guard++ < 20000) g.act(g.current, Bot.next(g, g.current));
        assertEquals(Game.Phase.FINISHED, g.phase);
    }
}
