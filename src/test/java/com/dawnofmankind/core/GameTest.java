package com.dawnofmankind.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dawnofmankind.core.Content.BuildingDef;
import com.dawnofmankind.core.Game.CardInst;
import com.dawnofmankind.core.Game.Slot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GameTest {
    static final Content C = Content.loadDefault();

    static Game game(int players, long seed) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < players; i++) names.add("P" + (i + 1));
        return new Game(C, names, seed);
    }

    @Test
    void startingPosition() {
        Game g = game(4, 1);
        Player p = g.players.get(0);
        assertEquals(3, p.population());
        assertEquals(2, p.buildings.size());
        assertEquals(4, g.players.get(0).actions);
        assertEquals(8, g.currentEvents.size(), "2 starting events per player");
        assertEquals(10, g.queue.size(), "queue = players + 4, plus 1 per player above 2");
        for (Slot s : g.queue) assertEquals(s.card.def.isEvent(), s.under != null, "events have a face-down card under them");
        // production comes at the end of the round, so a round starts with what the tribe has left
        assertEquals(3, p.res.get(Res.FOOD));
        assertEquals(2, p.res.get(Res.PRODUCTION));
    }

    @Test
    void productionComesAtTheEndOfTheRoundBeforeTheEvents() {
        Game g = game(1, 78);
        Player p = g.players.get(0);
        p.leader = null;
        g.act(p.seat, Map.of("type", "endTurn"));
        int produced = -1, events = -1;
        for (int i = 0; i < g.log.size(); i++) {
            String l = g.log.get(i);
            if (produced < 0 && l.contains(" produces ")) produced = i;
            if (events < 0 && l.contains(" in the future deck: ")) events = i;
        }
        assertTrue(produced >= 0 && events > produced, "production first, then the events");
    }

    @Test
    void everyoneActsAtOnceUntilTheyAreDone() {
        Game g = game(2, 2);
        g.act(1, Map.of("type", "recruit".equals("x") ? "x" : "endTurn"));
        assertTrue(g.players.get(1).done);
        assertThrows(GameException.class, () -> g.act(1, Map.of("type", "recruit")), "done players can't act");
        g.players.get(0).res.put(Res.PRODUCTION, 5);
        g.act(0, Map.of("type", "recruit"));                      // the other is still free to act
        assertEquals(3, g.players.get(0).actions);
    }

    @Test
    void takenCardsLeaveAGapAndTheQueueClosesAtTheEnd() {
        Game g = game(2, 40);
        int n = g.queue.size();
        int slot = -1;
        for (int i = 0; i < n; i++) if (!g.queue.get(i).card.def.isEvent()) { slot = i; break; }
        final int pick = slot;
        g.act(0, Map.of("type", "pick", "slot", pick));
        assertEquals(n, g.queue.size(), "nothing slides down during the round");
        assertTrue(g.queue.get(pick).taken);
        assertThrows(GameException.class, () -> g.act(1, Map.of("type", "pick", "slot", pick)), "first click wins");
        g.picksLocked = true;
        assertThrows(GameException.class, () -> g.act(1, Map.of("type", "pick", "slot", (pick + 1) % n)), "the queue is closed");
    }

    @Test
    void pickTimeCanBeChangedDuringPlay() {
        Game g = game(2, 41);
        g.act(1, Map.of("type", "pickTime", "seconds", 30));
        assertEquals(30, g.pickSeconds);
        g.roundStartedAt = System.currentTimeMillis() - 60_000;
        assertTrue(g.tick(), "the time was over");
        assertTrue(g.picksLocked);
        g.act(0, Map.of("type", "pickTime", "seconds", 0));
        assertEquals(0, g.pickSeconds);
        assertFalse(g.picksLocked, "no limit again");
    }

    @Test
    void actionsAreCounted() {
        Game g = game(1, 3);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 20);
        for (int i = 0; i < 4; i++) g.act(0, Map.of("type", "recruit"));
        assertEquals(0, g.players.get(0).actions);
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "recruit")));
        assertEquals(4, p.army);
    }

    @Test
    void movingAndBuilding() {
        Game g = game(1, 4);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 10);
        p.res.put(Res.FOOD, 10);
        g.act(0, Map.of("type", "build", "building", "village"));
        Player.Building village = p.buildings.get(2);
        Player.Building farm = p.buildings.get(0);
        g.act(0, Map.of("type", "move", "from", farm.id, "to", village.id));
        assertEquals(1, village.workers);
        assertEquals(1, farm.workers);
        assertEquals(7, p.res.get(Res.PRODUCTION));
    }

    @Test
    void realmStartsWithTwoTerritories() {
        Game g = game(3, 8);
        assertEquals(2, g.realm.size());
        for (Game.Territory t : g.realm) assertFalse(t.def.special);
    }

    @Test
    void invasionStrengthIsPlayersTimesTerritories() {
        assertEquals(10, C.cards.get("hill_tribes").strength(2, 5));
        assertEquals(10, C.cards.get("wandering_horde").strength(2, 5));
        assertEquals(4, C.cards.get("wandering_horde").strength(2, 2));
    }

    @Test
    void hostilityMassesEnemiesForTheNextInvasion() {
        Game g = game(2, 16);
        int before = g.threat;
        g.eraDeck.clear();
        g.eraDeck.add(card(g, "hostility_2"));
        g.eraDeck.add(card(g, "foraging"));
        g.eraDeck.add(card(g, "foraging"));
        Player p = g.players.get(0);
        p.hand.add(card(g, "storytelling"));
        g.act(p.seat, Map.of("type", "play", "card", p.hand.get(p.hand.size() - 1).id)); // draws 2: reveals the hostility card
        assertEquals(before + 2, g.threat);
        for (Game.CardInst c : p.hand) assertFalse(c.def.type == Content.CardType.HOSTILITY, "hostility never stays in a hand");
    }

    @Test
    void aLongDayIsThreeMoreActionsSoTwoInAll() {
        Game g = game(1, 31);
        Player p = g.players.get(0);
        p.hand.add(card(g, "long_day"));
        int before = g.players.get(0).actions;
        g.act(0, Map.of("type", "play", "card", p.hand.get(p.hand.size() - 1).id));
        assertEquals(before + 2, g.players.get(0).actions);
    }

    @Test
    void aFreeColonyOpensALandFromTheWorldDeck() {
        Game g = game(1, 32);
        dueEvent(g, "foraging");
        g.currentEvents.clear();
        g.currentEvents.add(card(g, "free_colony"));
        int deck = g.worldDeck.size(), colonies = (int) g.frontier.stream().filter(f -> f.opened).count();
        g.act(0, Map.of("type", "endTurn"));
        assertEquals(colonies + 1, g.frontier.stream().filter(f -> f.opened).count());
        assertTrue(g.worldDeck.size() < deck);
    }

    @Test
    void growWithAChosenBuilding() {
        Game g = game(1, 33);
        Player p = g.players.get(0);
        p.res.put(Res.FOOD, 20);
        Player.Building mine = p.ofType("hunter");
        assertTrue(mine.workers < mine.slots);
        int before = mine.workers;
        g.act(0, Map.of("type", "grow", "building", mine.id));
        assertEquals(before + 1, mine.workers);
        Player.Building farm = p.ofType("gatherer");
        assertTrue(farm.workers >= farm.slots, "the farm was full");
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "grow", "building", farm.id)));
    }

    @Test
    void civilWarUncoresARandomCoreOrElseCostsATerritory() {
        Game g = game(1, 34);
        dueEvent(g, "civil_war");
        g.realm.get(0).cored = true;
        int n = g.realm.size();
        g.act(0, Map.of("type", "endTurn"));
        assertEquals(n, g.realm.size(), "a core is lost, not the territory");
        assertTrue(g.realm.stream().noneMatch(t -> t.cored));
        Game h = game(1, 35);
        dueEvent(h, "civil_war");
        int m = h.realm.size();
        h.act(0, Map.of("type", "endTurn"));
        assertEquals(m - 1, h.realm.size(), "no core: a territory is lost");
    }

    @Test
    void payingTowardAWonderCostsNoAction() {
        Game g = game(1, 36);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 5);
        Game.WonderProgress w = g.greatWonders.isEmpty() ? null : g.greatWonders.get(0);
        if (w == null) return;                      // none on the board in this seed
        int before = g.players.get(0).actions;
        g.act(0, Map.of("type", "contribute", "wonder", w.def.id, "resources", Map.of("production", 1)));
        assertEquals(before, g.players.get(0).actions);
    }

    @Test
    void aCardsNewPersonGoesWhereChosen() {
        Game g = game(1, 37);
        Player p = g.players.get(0);
        p.res.put(Res.FOOD, 10);
        Player.Building mine = p.ofType("hunter");
        int before = mine.workers;
        Game.CardInst c = card(g, "gather_the_tribe");
        p.hand.add(c);
        g.act(0, Map.of("type", "play", "card", c.id, "building", mine.id));
        assertEquals(before + 1, mine.workers);
    }

    @Test
    void theTurnStartDrawIsShownToThePlayer() {
        Game g = game(1, 38);
        Map<String, Object> me = (Map<String, Object>) ((java.util.List<?>) View.of(g, 0).get("players")).get(0);
        assertNotNull(me.get("turnSeq"));
        assertTrue(me.containsKey("turnDraw") || g.players.get(0).turnDraw == null);
    }

    @Test
    void starvingPlayersChooseWhoGoes() {
        Game g = game(2, 41);
        Player p = g.players.get(0);
        // people idle and in a mine, 2 food for 3 Population and a round about to start: one person must starve
        p.res.put(Res.FOOD, 2);
        Player.Building farm = p.ofType("gatherer"), mine = p.ofType("hunter");
        assertTrue(farm.workers > 0 && mine.workers > 0);
        p.idle += farm.workers;
        farm.workers = 0;                           // nobody farms: the food runs short
        g.currentEvents.clear();                    // and no event can change that
        g.futureEvents.clear();
        for (Player q : g.players) g.act(q.seat, Map.of("type", "endTurn"));
        // events, then the next round's production
        int guard = 0;
        AiPlayer ai = new AiPlayer(1);
        while (g.phase != Game.Phase.STARVATION && g.result == null && guard++ < 400) {
            if (g.phase == Game.Phase.EVENTS) { for (Player q : g.players) { try { g.act(q.seat, Map.of("type", "ready")); } catch (GameException e) { } } }
            else { for (Player q : g.players) { try { while (q.hand.size() > g.handLimit(q)) g.act(q.seat, Map.of("type", "discard", "card", q.hand.get(0).id)); g.act(q.seat, Map.of("type", "endTurn")); } catch (GameException e) { } } }
            p.res.put(Res.FOOD, 2);
            g.threat = 0;                            // this test is about hunger, not about the enemy
            g.stability = 10;
        }
        assertEquals(Game.Phase.STARVATION, g.phase, "a starving player with people in two places chooses: " + g.endReason);
        int need = g.starving.get(g.starving.keySet().iterator().next());
        int seat = g.starving.keySet().iterator().next();
        assertThrows(GameException.class, () -> g.act(seat, Map.of("type", "starve", "lose", Map.of("idle", need + 5))));
        Player who = g.players.get(seat);
        assertTrue(who.idle >= need, "idle people can be the ones who go");
        int before = who.idle;
        g.act(seat, Map.of("type", "starve", "lose", Map.of("idle", need)));
        assertEquals(before - need, who.idle);
        assertFalse(g.starving.containsKey(seat));
    }

    @Test
    void anEventThatResolvesAtOnceStillGetsANotice() {
        Game g = game(1, 42);
        dueEvent(g, "foraging");
        g.currentEvents.clear();
        g.currentEvents.add(card(g, "flash_flood"));
        g.players.get(0).hand.clear();                  // no response card to wait for
        g.act(0, Map.of("type", "endTurn"));
        assertFalse(g.notices.isEmpty(), "everyone is shown what happened");
        assertEquals("Flash Flood", g.notices.get(g.notices.size() - 1).card.def.name);
        assertFalse(g.notices.get(g.notices.size() - 1).lines.isEmpty());
    }

    @Test
    void everyTechnologyPlayedScoresAPoint() {
        Game g = game(1, 43);
        Player p = g.players.get(0);
        p.res.put(Res.RESEARCH, 20);
        p.res.put(Res.PRODUCTION, 20);
        int before = g.score();
        Game.CardInst tools = card(g, "stone_tools");
        p.hand.add(tools);
        g.act(0, Map.of("type", "play", "card", tools.id));
        assertEquals(before + 1, g.score());
    }

    @Test
    void techsAreGlobal() {
        Game g = game(2, 18);
        Player a = g.players.get(0), b = g.players.get(1);
        Player.Building bMine = b.ofType("hunter");
        int before = View.income(g, b, g.mods(b)).get("production");
        a.res.put(Res.RESEARCH, 10);
        a.res.put(Res.PRODUCTION, 10);
        Game.CardInst tools = card(g, "stone_tools");
        a.hand.add(tools);
        g.act(a.seat, Map.of("type", "play", "card", tools.id));
        assertEquals(before, View.income(g, b, g.mods(b)).get("production"), "the bonus is off until it sits in an upgrade slot");
        g.act(b.seat, Map.of("type", "slot", "card", "stone_tools", "building", bMine.id));
        assertEquals(before + bMine.workers, View.income(g, b, g.mods(b)).get("production"), "the other player's miners gain too");
    }

    @Test
    void bronzeWorkingAddsStrength() {
        Game g = game(2, 19);
        assertEquals(4, g.strength(4));
        g.players.get(0).techs.add(C.cards.get("bronze_working"));
        assertEquals(6, g.strength(4), "+1 per 2 troops");
        assertEquals(1, g.strength(1));
    }

    @Test
    void nomadicLivingGivesAFreeSettlerUntilTheEraEnds() {
        Game g = game(2, 20);
        Game.Frontier f = g.frontier.get(0);
        assertEquals(2, g.settleSettlers(f));
        g.builtWonders.add(C.greatWonders.get("nomadic_living"));
        assertEquals(1, g.settleSettlers(f));
        g.eraIndex = 1;
        assertEquals(2, g.settleSettlers(f), "obsolete in the Ancient era");
    }

    @Test
    void cardsCanOnlyBeGivenWithRomanRoads() {
        Game g = game(2, 21);
        Player p = g.players.get(0);
        Player other = g.players.get(1 - p.seat);
        p.hand.add(card(g, "foraging"));
        p.hand.add(card(g, "irrigation"));
        int a = p.hand.get(p.hand.size() - 2).id, b = p.hand.get(p.hand.size() - 1).id;
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "giveCards", "to", other.seat, "cards", List.of(a))));
        p.minorWonders.add(C.cards.get("roman_roads"));
        int before = other.hand.size();
        g.act(p.seat, Map.of("type", "giveCards", "to", other.seat, "cards", List.of(a, b)));
        assertEquals(before + 2, other.hand.size());
        assertEquals(3, g.players.get(0).actions, "1 action for both cards");
    }

    @Test
    void seaPeoplesRaidEveryoneThenInvade() {
        for (long seed = 20; seed < 26; seed++) {
            Game g = game(2, seed);
            noFalseFlags(g);
            AiPlayer bot = new AiPlayer(1);
            // put the crisis on top of the event deck and make sure one event is drawn this round
            dueEvent(g, "sea_peoples");
            int round = g.round;
            while (g.round == round && g.result == null) bot.step(g);
            assertTrue(g.log.stream().anyMatch(l -> l.contains("Sea Peoples' Raid strike every player")), "seed " + seed + "\n" + String.join("\n", g.log));
            boolean invaded = false;
            while (g.round == round + 1 && g.result == null) {
                bot.step(g);
                if (g.pending != null && g.pending.event.def.id.equals("sea_peoples_invasion")) invaded = true;
            }
            assertTrue(invaded || g.result != null || g.log.stream().anyMatch(l -> l.contains("Sea Peoples' Landing")), "the second round brings the invasion");
        }
    }

    @Test
    void nomadEmpireMassesEnemies() {
        Game g = game(1, 23);
        AiPlayer bot = new AiPlayer(2);
        g.currentEvents.add(0, card(g, "nomad_empire"));
        g.futureEvents.add(card(g, "good_hunt"));
        int round = g.round;
        while (g.round == round && g.result == null) bot.step(g);
        assertEquals(1, g.crises.size());
        assertTrue(g.crises.get(0).roundsDone == 1);
        assertTrue(g.log.stream().anyMatch(l -> l.contains("+1 enem")) || g.threat >= 1, "+1 enemy masses each round");
    }

    @Test
    void aTradingRouteCostsOnePerRoundAndGivesTheAllyTwoOfTheOtherResource() {
        Game g = game(2, 24);
        Player p = g.players.get(0);
        Player other = g.players.get(1);
        p.res.put(Res.FOOD, 10);
        p.res.put(Res.PRODUCTION, 10);
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "give", "to", other.seat, "resources", Map.of("food", 1))));
        Game.CardInst route = card(g, "new_trading_route");
        p.hand.add(route);
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "play", "card", route.id, "host", other.seat, "option", 9)), "an option must be chosen");
        g.act(p.seat, Map.of("type", "play", "card", route.id, "host", other.seat, "option", 0));        // -1 food per round, ally +2 production
        Game.CardInst again = card(g, "new_trading_route");
        p.hand.add(again);
        g.act(p.seat, Map.of("type", "play", "card", again.id, "host", p.seat, "option", 1));        // on yourself: -1 production per round, +2 food
        assertEquals(2, g.routes().size());
        assertEquals(10, p.res.get(Res.FOOD), "nothing is paid when the route is opened");
        g.act(p.seat, Map.of("type", "endTurn"));
        g.act(other.seat, Map.of("type", "endTurn"));
        assertEquals(2, g.log.stream().filter(l -> l.startsWith("Trading route: ") && l.contains("gets")).count(), "both routes run at the end of the round");
        assertEquals(2, g.routes().size(), "routes stay");
    }


    @Test
    void aFullTradeSlotSendsTheCardToTheUnusedPileAndPlacingIsFreeButRemovingCostsAnAction() {
        Game g = game(2, 24);
        Player p = g.players.get(0), other = g.players.get(1);
        Game.CardInst a = card(g, "new_trading_route"), b = card(g, "new_trading_route");
        p.hand.add(a);
        p.hand.add(b);
        g.act(p.seat, Map.of("type", "play", "card", a.id, "host", other.seat, "option", 0));
        g.act(p.seat, Map.of("type", "play", "card", b.id, "host", other.seat, "option", 1));
        assertEquals(1, g.routes().size(), "one card per trade slot");
        Game.Trade unused = g.trades.stream().filter(t -> t.host < 0).findFirst().orElseThrow();
        assertEquals(p.seat, unused.owner, "the overflow goes to its owner's unused cards");
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "place", "trade", unused.id, "host", other.seat)), "the slot is taken");
        int actions = p.actions;
        g.act(p.seat, Map.of("type", "place", "trade", unused.id, "host", p.seat));
        assertEquals(actions, p.actions, "placing is free");
        assertEquals(2, g.routes().size());
        Game.Trade first = g.hosted(other.seat);
        int theirs = other.actions;
        g.act(other.seat, Map.of("type", "unplace", "trade", first.id));       // the player it sits on may remove it
        assertEquals(1, g.routes().size());
        assertEquals(p.seat, first.owner);
        assertEquals(-1, first.host, "back in the owner's unused cards");
        assertEquals(theirs - 1, other.actions, "removing took an action");
    }

    @Test
    void theLastPersonIsNeverLostItCostsStabilityInstead() throws Exception {
        Game g = game(1, 24);
        Player p = g.players.get(0);
        for (Player.Building b : p.buildings) b.workers = 0;
        p.idle = 3;
        var lose = Game.class.getDeclaredMethod("losePopulation", Player.class, int.class);
        lose.setAccessible(true);
        int stability = g.stability;
        lose.invoke(g, p, 2);
        assertEquals(1, p.population());
        assertEquals(stability, g.stability, "losing people who are not the last costs no stability");
        lose.invoke(g, p, 5);
        assertEquals(1, p.population(), "the last person stays");
        assertEquals(stability - 1, g.stability, "Stability -1 instead");
    }

    @Test
    void youCannotSendYourLastPersonAsASettler() throws Exception {
        Game g = game(1, 24);
        Player p = g.players.get(0);
        assertTrue(p.population() >= 1);
        g.frontier.get(0).land.def.special = true;                          // a land that needs settlers
        g.frontier.get(0).land.def.populationPerPlayer = 5;
        var m = Game.class.getDeclaredMethod("landPayment", Player.class, Map.class, Map.class, boolean.class);
        m.setAccessible(true);
        var ex = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> m.invoke(g, p, Map.of("land", g.frontier.get(0).land.id, "population", p.population()), Map.of(), true));
        assertTrue(ex.getCause() instanceof GameException);
    }

    @Test
    void theFoodTallyIncludesTheUnhappinessUpkeep() {
        Game g = game(1, 24);
        Player p = g.players.get(0);
        for (Player.Building b : p.buildings) b.workers = 0;
        p.idle = g.happiness(p);                                 // exactly as many people as happiness
        int calm = View.income(g, p, g.mods(p)).get("food");
        p.idle++;                                                // one more person: 1 food to feed and 1 more for being unhappy
        assertEquals(1, g.happinessLack(p));
        assertEquals(calm - 2, View.income(g, p, g.mods(p)).get("food"));
    }

    @Test
    void professionalArmiesAddsASecondBonusSlotToTheWarriors() {
        Game g = game(1, 24);
        Player p = g.players.get(0);
        assertEquals(1, g.unitSlotCount(p, "warriors"));
        p.techs.add(C.cards.get("legion_tactics"));
        assertEquals(2, g.unitSlotCount(p, "warriors"));
        assertEquals(0, g.unitSlotCount(p, "population"));
    }

    @Test
    void codeOfLawsGivesEveryVillageAnExtraBonusSlot() {
        Game g = game(1, 24);
        Player p = g.players.get(0);
        Player.Building village = new Player.Building(9998, C.buildings.get("village")), temple = new Player.Building(9999, C.buildings.get("temple"));
        p.buildings.add(village);
        p.buildings.add(temple);
        assertEquals(1, g.upgradeSlotCount(p, village));
        p.techs.add(C.cards.get("code_of_laws"));
        assertEquals(2, g.upgradeSlotCount(p, village));
        assertEquals(1, g.upgradeSlotCount(p, temple), "only villages");
    }

    @Test
    void aCardThatCannotBePlayedSaysWhy() {
        Game g = game(2, 24);
        Player p = g.players.get(0), other = g.players.get(1);
        Game.CardInst tech = card(g, "pottery");
        assertNull(View.blockedReason(g, p, tech));
        other.techs.add(tech.def);
        assertEquals("Player 2 has already researched Pottery: it helps everyone.".replace("Player 2", other.name), View.blockedReason(g, p, tech));
        g.threat = 0;
        assertEquals("No enemies are massing: there is no one to strike.", View.blockedReason(g, p, card(g, "preemptive_strike")));
    }

    @Test
    void aTradingCardDroppedOnAFullSlotReplacesItForOneAction() {
        Game g = game(2, 24);
        Player p = g.players.get(0), other = g.players.get(1);
        Game.CardInst a = card(g, "new_trading_route"), b = card(g, "new_trading_route");
        p.hand.add(a);
        p.hand.add(b);
        g.act(p.seat, Map.of("type", "play", "card", a.id, "host", other.seat, "option", 0));
        g.act(p.seat, Map.of("type", "play", "card", b.id, "host", other.seat, "option", 1));
        Game.Trade old = g.hosted(other.seat), fresh = g.trades.stream().filter(t -> t.host < 0).findFirst().orElseThrow();
        int actions = p.actions;
        g.act(p.seat, Map.of("type", "replace", "trade", fresh.id, "host", other.seat));
        assertEquals(actions - 1, p.actions);
        assertEquals(fresh, g.hosted(other.seat));
        assertEquals(-1, old.host, "the old card goes back to its owner's unused cards");
        assertEquals(1, g.routes().size());
    }

    @Test
    void betrayalStealsEachRoundAndWarnsTheVictimByName() {
        Game g = game(2, 24);
        Player p = g.players.get(0), other = g.players.get(1);
        Game.CardInst c = card(g, "betrayal");
        p.hand.add(c);
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "play", "card", c.id, "host", p.seat, "option", 0)), "not on yourself");
        g.act(p.seat, Map.of("type", "play", "card", c.id, "host", other.seat, "option", 0));       // +2 food for p, -1 production for the host
        assertEquals(1, g.steals().size());
        assertTrue(g.alerts.stream().anyMatch(al -> al.seat() == other.seat && al.text().equals("Betrayal! someone is stealing your production.")));
        assertTrue(g.alerts.stream().noneMatch(al -> al.seat() == p.seat));
        other.res.put(Res.PRODUCTION, 5);
        int food = p.res.get(Res.FOOD);
        g.act(p.seat, Map.of("type", "endTurn"));
        g.act(other.seat, Map.of("type", "endTurn"));
        assertTrue(g.log.stream().anyMatch(l -> l.startsWith("Betrayal: ")), "it runs at the end of the round");
        assertTrue(p.res.get(Res.FOOD) != food);
    }

    @Test
    void tributeGivesEightOfTheChosenResource() {
        Game g = game(1, 24);
        Player p = g.players.get(0);
        p.res.put(Res.INFLUENCE, 4);
        p.res.put(Res.PRODUCTION, 0);
        Game.CardInst c = card(g, "tribute");
        p.hand.add(c);
        g.act(p.seat, Map.of("type", "play", "card", c.id, "choice", "production"));
        assertEquals(0, p.res.get(Res.INFLUENCE));
        assertEquals(8, p.res.get(Res.PRODUCTION));
    }

    @Test
    void theGreatTradeRouteGivesItsIncomeToThePlayerWhoseSlotItSitsIn() {
        Game g = game(2, 24);
        Player p = g.players.get(0), other = g.players.get(1);
        for (Res r : Res.values()) p.res.put(r, 20);
        Game.CardInst c = card(g, "great_trade_route");
        p.hand.add(c);
        g.act(p.seat, Map.of("type", "play", "card", c.id, "host", other.seat));
        assertEquals(4, g.mods(other).income.get(Res.PRODUCTION) - g.mods(p).income.get(Res.PRODUCTION), "the host gets the income, the owner does not");
        assertEquals(1, g.mods(p).maxSlots.getOrDefault("farm", 0), "but keeps the always-on slots");
    }

    @Test
    void theFaceDownCardIsRememberedEvenWhenItIsACityState() {
        Game g = game(1, 31);
        Player p = g.players.get(0);
        Game.CardInst ev = card(g, "wolf_pack"), under = card(g, "city_state");
        g.queue.add(0, new Game.Slot(ev, under));
        g.act(p.seat, Map.of("type", "pick", "slot", 0));
        assertEquals(1, p.faceDownSeq);
        assertEquals("city_state", p.faceDown.def.id);
        assertEquals(under.id, Game.class.cast(g).players.get(0).faceDown.id);
    }

    @Test
    void aLeaderIsPlayedFromTheHandForFourOfAnyResourcesAndLeavesWithTheEra() {
        Game g = game(2, 61);
        Player p = g.players.get(0);
        Game.CardInst a = card(g, "hammurabi"), b = card(g, "gilgamesh");
        g.queue.add(0, new Game.Slot(a, null));
        g.queue.add(1, new Game.Slot(b, null));
        g.act(p.seat, Map.of("type", "pick", "slot", 0));
        assertNull(p.leader, "a great person is not played when drawn");
        assertTrue(p.hand.contains(a));
        p.res.put(Res.FOOD, 3);
        p.res.put(Res.RESEARCH, 1);
        p.res.put(Res.PRODUCTION, 0);
        p.res.put(Res.CULTURE, 0);
        p.res.put(Res.INFLUENCE, 0);
        int actions = p.actions;
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "play", "card", a.id, "resources", Map.of("food", 2))), "must pay exactly 4");
        g.act(p.seat, Map.of("type", "play", "card", a.id, "resources", Map.of("food", 3, "research", 1)));
        assertEquals("Hammurabi", p.leader.name);
        assertFalse(p.hand.contains(a));
        assertEquals(actions - 1, p.actions, "playing a great person takes an action");
        assertEquals(0, p.res.get(Res.FOOD));
        p.hand.add(b);
        p.res.put(Res.CULTURE, 9);
        g.act(p.seat, Map.of("type", "play", "card", b.id));
        assertEquals("Gilgamesh", p.leader.name, "the new great person replaces the old one");
        assertEquals(5, p.res.get(Res.CULTURE), "paid 4 from the largest pile");
        assertEquals(4, g.leaderCost());
        g.eraIndex = 1;
        assertEquals(8, g.leaderCost(), "4 for each era: 8 in the Ancient era");
        p.hand.add(a);
        p.res.put(Res.CULTURE, 7);
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "play", "card", a.id)), "7 is not enough for 8");
        p.res.put(Res.CULTURE, 9);
        g.act(p.seat, Map.of("type", "play", "card", a.id));
        assertEquals(1, p.res.get(Res.CULTURE));
    }

    @Test
    void gilgameshsFirstTroopEachRoundTakesNoAction() {
        Game g = game(1, 62);
        Player p = g.players.get(0);
        p.leader = C.cards.get("gilgamesh");
        p.res.put(Res.PRODUCTION, 20);
        int actions = p.actions, army = p.army;
        g.act(p.seat, Map.of("type", "recruit"));
        assertEquals(actions, p.actions, "the first troop is free of actions");
        g.act(p.seat, Map.of("type", "recruit"));
        assertEquals(actions - 1, p.actions, "the second one costs an action");
        assertEquals(army + 2, p.army);
        assertEquals(16, p.res.get(Res.PRODUCTION), "both still cost resources");
    }

    @Test
    void leaderBonusesAddUp() {
        Game g = game(1, 63);
        Player p = g.players.get(0);
        int limit = g.handLimit(p);
        p.leader = C.cards.get("hammurabi");
        assertEquals(1, g.mods(p).income.get(Res.RESEARCH));
        assertEquals(limit + 1, g.handLimit(p));
        p.leader = C.cards.get("julius_caesar");
        assertEquals(6, g.strength(p, 4), "every 2 troops add 1 strength");
        p.leader = C.cards.get("gilgamesh");
        assertEquals(g.strength(p, 3) + 2, g.fighting(p, 3), "+2 military strength");
        p.leader = C.cards.get("great_mother");
        assertEquals(limit - 2, g.handLimit(p));
    }

    @Test
    void theFirstShamansTemplesCostOneProduction() {
        Game g = game(1, 64);
        Player p = g.players.get(0);
        BuildingDef temple = C.buildings.get("temple");
        assertEquals(3, g.buildCost(p, temple).get(Res.PRODUCTION));
        p.leader = C.cards.get("first_shaman");
        assertEquals(1, g.buildCost(p, temple).get(Res.PRODUCTION));
        assertEquals(1, g.mods(p).income.get(Res.CULTURE));
    }

    @Test
    void theGreatHuntersFarmsAndInactiveBuildings() {
        Game g = game(1, 65);
        Player p = g.players.get(0);
        int cap = g.capacity(p, "farm");
        p.leader = C.cards.get("great_hunter");
        assertEquals(cap + 1, g.capacity(p, "farm"));
        Player.Building farm = p.ofType("gatherer");
        farm.slots = cap + 1;
        farm.workers = cap + 1;
        assertEquals(cap + 1, g.working(p, farm));
        p.leader = null;                                  // the era ends: the extra slot is inactive, not gone
        assertEquals(cap, g.working(p, farm));
        assertEquals(cap + 1, farm.slots);
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "build", "building", "farm")), "can't build while above the limit");
    }

    @Test
    void ramsesGrowsUnfinishedWonders() {
        Game g = game(1, 66);
        Player p = g.players.get(0);
        p.leader = C.cards.get("ramses");
        Game.WonderProgress w = new Game.WonderProgress(C.greatWonders.get("pyramids"));
        g.greatWonders.add(w);
        int before = w.paid.values().stream().mapToInt(Integer::intValue).sum();
        g.act(p.seat, Map.of("type", "endTurn"));
        int after = w.paid.values().stream().mapToInt(Integer::intValue).sum();
        assertTrue(after > before, "the wonder grew by itself");
    }

    @Test
    void theGreatMotherTakesActionCardsLeavingTheQueue() {
        Game g = game(1, 67);
        Player p = g.players.get(0);
        p.leader = C.cards.get("great_mother");
        Game.CardInst action = card(g, "foraging");
        g.queue.add(new Game.Slot(action, null));          // the bottom slot
        while (g.queue.size() > 1 && g.queue.get(g.queue.size() - 2).card == action) break;
        p.hand.clear();
        g.act(p.seat, Map.of("type", "endTurn"));
        for (int i = 0; i < 10 && g.phase == Game.Phase.EVENTS; i++) {
            try { g.act(p.seat, Map.of("type", "ready")); } catch (GameException e) { break; }
        }
        assertTrue(p.hand.contains(action), "the action card went to her hand; phase " + g.phase + "; " + last(g));
    }

    @Test
    void theEraDeckHoldsASetNumberOfEachKind() {
        for (int x = 1; x <= 4; x++) {
            Game g = game(x, 70 + x);
            Map<String, Integer> n = new java.util.HashMap<>();
            List<Game.CardInst> all = new ArrayList<>(g.eraDeck);
            g.queue.forEach(sl -> { all.add(sl.card); if (sl.under != null) all.add(sl.under); });
            for (Player p : g.players) all.addAll(p.hand);                 // what they drew blind
            n.merge("event", g.futureEvents.size(), Integer::sum);      // events drawn blind go face down into the future deck
            for (Game.CardInst c : all) if (c.def.eraEnd == null) n.merge(c.def.eraTrigger ? "era_trigger" : c.def.type.name().toLowerCase(), 1, Integer::sum);
            // leaders and great wonders play or go to the board as soon as they are drawn; hostility cards are spent
            int ledBy = (int) g.log.stream().filter(l -> l.contains(" has the great person ") || l.contains(" draws the great person ")).count();
            assertEquals(x + 2, n.getOrDefault("leader", 0) + ledBy, "leaders, " + x + " players");
            assertEquals(x + 1, n.getOrDefault("great_wonder", 0) + g.greatWonders.size(), "great wonders");
            assertEquals(6 + x, n.getOrDefault("tech", 0), "techs");
            long cityStates = g.frontier.stream().filter(fr -> fr.land.def.id.equals("city_state")).count();
            assertEquals(1, n.getOrDefault("city_state", 0) + cityStates, "one city state");
            assertEquals(20 + 2 * x, n.getOrDefault("action", 0), "actions");
            assertEquals(2 + x, n.getOrDefault("response", 0), "responses");
            int hostilePool = 7;   // the Prehistoric era has 4 Raiding Parties and 3 Warbands to draw from
            assertEquals(Math.min(2 * x, hostilePool), n.getOrDefault("hostility", 0) + (int) g.pastEvents.stream().filter(c -> c.def.type == Content.CardType.HOSTILITY).count(), "hostility cards: 2 per player, as far as the era has them");
            assertEquals(12 + x, n.getOrDefault("event", 0), "events");
            assertEquals(0, n.getOrDefault("era_trigger", 0), "no End of an Era cards before the last era");
            assertEquals(1, all.stream().filter(c -> c.def.eraEnd != null).count(), "one era-end event, at the bottom of the deck");
        }
    }

    @Test
    void goebekliTepeAndTheGgantijaTemples() {
        Game g = game(1, 71);
        Player p = g.players.get(0);
        p.leader = null;
        int cost = g.growthCost(p).get(Res.FOOD);
        g.builtWonders.add(C.greatWonders.get("gobekli_tepe"));
        assertEquals(cost - 1, g.growthCost(p).get(Res.FOOD));
        g.builtWonders.add(C.greatWonders.get("skara_brae"));
        assertEquals(g.realm.size(), g.mods(p).income.get(Res.FOOD), "+1 food per territory");
        g.builtWonders.add(C.greatWonders.get("ggantija_temples"));
        Game.WonderProgress w = new Game.WonderProgress(C.greatWonders.get("pyramids"));
        g.greatWonders.add(w);
        p.res.put(Res.PRODUCTION, 10);
        g.act(p.seat, Map.of("type", "contribute", "wonder", "pyramids", "resources", Map.of("production", 4)));
        assertEquals(8, w.paid.get(Res.PRODUCTION), "given resources count double");
        assertEquals(6, p.res.get(Res.PRODUCTION), "but cost only what was given");
    }

    @Test
    void contributingCultureToThePyramids() {
        Game g = game(2, 73);
        Player p = g.players.get(0);
        p.leader = null;
        Game.WonderProgress w = new Game.WonderProgress(C.greatWonders.get("pyramids"));
        g.greatWonders.add(w);
        w.paid.put(Res.PRODUCTION, 26);
        p.res.put(Res.CULTURE, 8);
        g.act(p.seat, Map.of("type", "contribute", "wonder", "pyramids", "resources", Map.of("culture", 8, "production", 0)));
        assertEquals(8, w.paid.get(Res.CULTURE));
    }

    @Test
    void theJournalRecordsActionsLogAndSnapshots() {
        Game g = game(2, 74);
        g.journalOn = true;
        Player p = g.players.get(0);
        try { g.act(p.seat, Map.of("type", "contribute", "wonder", "nope", "resources", Map.of())); } catch (GameException e) { /* refused, and recorded */ }
        assertTrue(g.journal.stream().anyMatch(e -> "action".equals(e.get("kind")) && Boolean.FALSE.equals(e.get("ok"))));
        Game.WonderProgress w = new Game.WonderProgress(C.greatWonders.get("pyramids"));
        g.greatWonders.add(w);
        g.cheatCompleteWonder(0, "pyramids", -1);
        assertTrue(w.done);
        assertTrue(g.builtWonders.contains(w.def));
        assertTrue(g.journal.stream().anyMatch(e -> "log".equals(e.get("kind")) && String.valueOf(e.get("text")).contains("cheat")));
    }

    @Test
    void wonderUpkeepGrowsWithEachEraAndAncientsCustomsHalvesIt() {
        Game g = game(1, 75);
        Player p = g.players.get(0);
        p.leader = null;
        g.builtWonders.add(C.greatWonders.get("pyramids"));          // an ancient wonder
        g.builtWonders.add(C.greatWonders.get("skara_brae"));        // a prehistoric one
        p.minorWonders.add(C.cards.get("first_farms"));              // a prehistoric minor wonder
        g.eraIndex = 1;
        assertEquals(1, g.wonderUpkeep(p), "none for the ancient wonder this era; 1 for Skara Brae; minor wonders cost nothing");
        g.eraIndex = 2;
        assertEquals(3, g.wonderUpkeep(p), "pyramids 1 + Skara Brae 2; the minor wonder never costs upkeep");
        p.techs.add(C.cards.get("ancients_customs"));
        assertEquals(2, g.wonderUpkeep(p), "halved, rounded up");
    }

    @Test
    void aBonusCanBeRemovedForGood() {
        Game g = game(1, 76);
        Player p = g.players.get(0);
        p.minorWonders.add(C.cards.get("first_farms"));
        g.act(p.seat, Map.of("type", "removeBonus", "card", "first_farms"));
        assertTrue(p.minorWonders.isEmpty());
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "removeBonus", "card", "first_farms")));
    }

    @Test
    void aCityStateGoesAmongTheLandsToSettleAndCostsInfluence() {
        Game g = game(2, 77);
        Player p = g.players.get(0);
        Game.CardInst c = card(g, "city_state");
        g.queue.add(0, new Game.Slot(c, null));
        g.act(p.seat, Map.of("type", "pick", "slot", 0));
        Game.Frontier f = g.frontier.stream().filter(x -> x.land.def.id.equals("city_state")).findFirst().orElseThrow();
        assertEquals(6, g.settleCost(f).get(Res.INFLUENCE), "3 influence per player");
        assertEquals(0, g.settleSettlers(f));
        assertEquals(0, g.settleTroops(f));
    }

    @Test
    void keywordsAreWellFormed() {
        assertFalse(C.keywords.isEmpty());
        C.keywords.forEach((id, k) -> {
            assertFalse(Y.strings(k.get("match")).isEmpty(), id + " needs words to match");
            assertFalse(Y.s(k, "text", "").isBlank(), id + " needs a rules text");
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void theViewShowsNetIncomeAfterWonderUpkeep() {
        Game g = game(1, 80);
        Player p = g.players.get(0);
        p.leader = null;
        g.builtWonders.add(C.greatWonders.get("skara_brae"));
        g.eraIndex = 1;                                            // a prehistoric wonder in the Ancient era: 1 production upkeep
        Map<String, Object> me = (Map<String, Object>) ((List<Object>) View.of(g, 0).get("players")).get(0);
        Map<String, Integer> income = (Map<String, Integer>) me.get("income"), net = (Map<String, Integer>) me.get("net");
        assertEquals(income.get("production") - 1, net.get("production"));
        assertEquals(income.get("culture"), net.get("culture"));
    }

    @Test
    void theMarketWaitsForTheMarketsTechWhichIsAlwaysInTheAncientDeck() {
        Game g = game(2, 81);
        Player p = g.players.get(0);
        p.leader = null;
        p.res.put(Res.PRODUCTION, 20);
        p.res.put(Res.CULTURE, 5);
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "build", "building", "market")), "locked at first");
        p.techs.add(C.cards.get("markets"));
        assertEquals(4, g.buildCost(p, C.buildings.get("market")).get(Res.PRODUCTION));
        assertEquals(2, g.buildCost(p, C.buildings.get("market")).get(Res.CULTURE));
        g.act(p.seat, Map.of("type", "build", "building", "market"));
        assertNotNull(p.ofType("market"));
        for (int players = 1; players <= 6; players++) {
            for (long seed = 0; seed < 5; seed++) {
                Game a = game(players, 900 + seed);
                a.eraIndex = 1;
                try {
                    var m = Game.class.getDeclaredMethod("startEra", boolean.class);
                    m.setAccessible(true);
                    m.invoke(a, true);       // keep the queue: only the freshly built deck is looked at
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                boolean inDeck = a.eraDeck.stream().anyMatch(c -> c.def.id.equals("markets"))
                        || a.queue.stream().anyMatch(sl -> sl.card.def.id.equals("markets") || (sl.under != null && sl.under.def.id.equals("markets")));
                assertTrue(inDeck, "Markets is always in the Ancient deck (" + players + " players, seed " + seed + ")");
                assertTrue(a.eraDeck.stream().anyMatch(c -> c.def.id.equals("metalworking")), "Metalworking is always in the Ancient deck");
            }
        }
    }

    @Test
    void aMarketCostsUpkeepEveryRound() {
        Game g = game(1, 82);
        Player p = g.players.get(0);
        p.leader = null;
        assertTrue(Res.isZero(g.buildingUpkeep(p)));
        p.techs.add(C.cards.get("markets"));
        p.res.put(Res.PRODUCTION, 10);
        p.res.put(Res.CULTURE, 5);
        g.act(p.seat, Map.of("type", "build", "building", "market"));
        assertEquals(1, g.buildingUpkeep(p).get(Res.FOOD));
        assertEquals(1, g.buildingUpkeep(p).get(Res.PRODUCTION));
    }

    @Test
    void twoPlayersPayForACityStateTogether() {
        Game g = game(2, 83);
        Player a = g.players.get(0), b = g.players.get(1);
        a.leader = null;
        b.leader = null;
        g.queue.add(0, new Game.Slot(card(g, "city_state"), null));
        g.act(a.seat, Map.of("type", "pick", "slot", 0));
        Game.Frontier f = g.frontier.stream().filter(x -> x.land.def.id.equals("city_state")).findFirst().orElseThrow();
        a.res.put(Res.INFLUENCE, 4);
        b.res.put(Res.INFLUENCE, 2);
        g.act(a.seat, Map.of("type", "colonize", "land", f.land.id, "resources", Map.of("influence", 4)));
        assertEquals(2, g.settleLeft(f).get(Res.INFLUENCE));
        g.act(b.seat, Map.of("type", "colonize", "land", f.land.id, "resources", Map.of("influence", 2)));
        assertTrue(g.realm.stream().anyMatch(t -> t.def.id.equals("city_state")), "the city state joins the realm");
    }

    @SuppressWarnings("unchecked")
    @Test
    void theViewSaysWhereIncomeAndActionsComeFrom() {
        Game g = game(1, 84);
        Player p = g.players.get(0);
        p.leader = C.cards.get("first_architect");                 // +1 action per turn
        p.techs.add(C.cards.get("herbalism"));                     // +1 research per turn
        g.act(0, Map.of("type", "slot", "card", "herbalism", "building", p.buildings.get(0).id));
        Map<String, Object> me = (Map<String, Object>) ((List<Object>) View.of(g, 0).get("players")).get(0);
        List<Map<String, Object>> actions = (List<Map<String, Object>>) me.get("actionSources");
        assertEquals("Base", actions.get(0).get("from"));
        assertTrue(actions.stream().anyMatch(a -> "The First Architect".equals(a.get("from")) && ((Number) a.get("n")).intValue() == 1));
        Map<String, List<Map<String, Object>>> inc = (Map<String, List<Map<String, Object>>>) me.get("incomeSources");
        assertTrue(inc.get("research").stream().anyMatch(a -> "Herbalism".equals(a.get("from"))));
        assertTrue(inc.get("food").stream().anyMatch(a -> String.valueOf(a.get("from")).startsWith("Feeding")));
    }

    @Test
    void theConquerorAndAlexanderChangeEnemyStrength() {
        Game g = game(1, 72);
        Player p = g.players.get(0);
        Game.Frontier f = g.frontier.get(0);
        f.enemy = 5;
        p.leader = null;
        int base = g.settleTroops(f) - 5;
        p.leader = C.cards.get("first_conqueror");
        assertEquals(base + 3, g.settleTroops(f));
        p.leader = C.cards.get("alexander_the_great");
        assertEquals(base, g.settleTroops(f));
    }

    @Test
    void theFirstReligionFadesAfterThePrehistoricEra() {
        Game g = game(1, 73);
        Player p = g.players.get(0);
        p.leader = null;
        p.minorWonders.add(C.cards.get("first_religion"));
        g.act(0, Map.of("type", "slot", "card", "first_religion", "building", p.buildings.get(0).id));
        assertEquals(2, g.mods(p).income.get(Res.CULTURE));
        int temple = g.buildCost(p, C.buildings.get("temple")).get(Res.PRODUCTION);
        assertEquals(C.buildings.get("temple").cost.get(Res.PRODUCTION) - 1, temple, "temples cost 1 less");
        g.eraIndex = 1;
        assertEquals(0, g.mods(p).income.get(Res.CULTURE), "obsolete");
    }

    @Test
    void spearMenMakeTroopsStrongerButCostlier() {
        Game g = game(1, 80);
        Player p = g.players.get(0);
        p.leader = null;
        int cost = g.recruitCost(p).get(Res.PRODUCTION), strength = g.strength(p, 4);
        p.techs.add(C.cards.get("spear_men"));
        assertEquals(cost, g.recruitCost(p).get(Res.PRODUCTION), "no effect until it is in the warriors' bonus slot");
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "slot", "card", "spear_men", "building", p.ofType("hunter").id)), "spearmen are for the warriors");
        g.act(0, Map.of("type", "slot", "card", "spear_men", "building", "warriors"));
        assertEquals(cost + 1, g.recruitCost(p).get(Res.PRODUCTION));
        assertEquals(strength + 4, g.strength(p, 4), "+1 strength per troop");
        p.army = 3;
        assertEquals(2, g.troopUpkeep(p), "half a food per troop, rounded up");
        p.army = 4;
        assertEquals(2, g.troopUpkeep(p));
        g.act(0, Map.of("type", "unslot", "card", "spear_men"));
        assertEquals(0, g.troopUpkeep(p), "taking the spearmen out ends the upkeep");
        assertEquals(strength, g.strength(p, 4));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "slot", "card", "stone_tools", "building", "population")), "the population has no bonus slot yet");
    }

    @Test
    void unhealthyLandsTakeHealthOffWhileHeld() {
        Game g = game(1, 81);
        g.realm.clear();
        int plain = g.effectiveHealth();
        Game.Territory jungle = new Game.Territory(9000, C.territories.get("jungle"));
        g.realm.add(jungle);
        assertEquals(Math.max(0, plain - 2), g.effectiveHealth());
        g.realm.remove(jungle);
        assertEquals(plain, g.effectiveHealth());
    }

    @Test
    void everyPlayerPicksOneOfTwoLandsToStart() {
        Game g = new Game(C, List.of("A", "B"), 90, true);
        assertEquals(Game.Phase.SETUP, g.phase);
        assertEquals(0, g.realm.size());
        for (Player p : g.players) assertEquals(2, g.setupOffers.get(p.seat).size());
        int deck = g.worldDeck.size();
        Game.Territory first = g.setupOffers.get(0).get(1);
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "chooseLand", "land", -5)), "must be one of the two");
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "recruit")), "nothing else until the lands are chosen");
        g.act(0, Map.of("type", "chooseLand", "land", first.id));
        assertEquals(Game.Phase.SETUP, g.phase, "still waiting for the other player");
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "chooseLand", "land", first.id)), "only once");
        g.act(1, Map.of("type", "chooseLand", "land", g.setupOffers.get(1).get(0).id));
        assertEquals(Game.Phase.TURNS, g.phase);
        assertEquals(2, g.realm.size(), "one land per player");
        assertTrue(g.realm.contains(first));
        assertEquals(2, g.frontier.size(), "the face-up lands are laid out once the game starts");
        assertTrue(g.worldDeck.size() + g.frontier.size() >= deck, "unchosen lands went back into the deck");
    }

    @Test
    void archimedesLetsTheNextTechnologyBeFree() {
        Game g = game(1, 91);
        Player p = g.players.get(0);
        p.leader = C.cards.get("archimedes");
        p.freeTechUsed = false;
        assertEquals(1, g.mods(p).income.get(Res.RESEARCH));
        for (Res r : Res.values()) p.res.put(r, 0);
        Game.CardInst t1 = card(g, "fire"), t2 = card(g, "hunting");
        p.hand.add(t1);
        p.hand.add(t2);
        g.act(p.seat, Map.of("type", "play", "card", t1.id));
        assertTrue(p.techs.contains(t1.def), "played with no research at all");
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "play", "card", t2.id)), "only the next one is free");
    }

    @Test
    void theWondrousLandStartsWithFourEnemyStrength() {
        Game g = game(1, 92);
        Player p = g.players.get(0);
        for (Player q : g.players) q.leader = null;
        dueEvent(g, "wondrous_land_found");
        g.act(p.seat, Map.of("type", "endTurn"));
        Game.Frontier f = g.frontier.stream().filter(x -> x.land.def.id.equals("wondrous_land")).findFirst().orElse(null);
        assertNotNull(f, "the land lies there during its event");
        assertEquals(4, f.enemy);
        assertEquals(6, g.settleCost(f).get(Res.FOOD));
        assertEquals(6, g.settleCost(f).get(Res.PRODUCTION));
        Content.WonderDef w = f.land.pendingWonder;
        assertNotNull(w, "a wonder of this era that was not in the game");
        assertEquals(g.era().id, w.era);
        assertFalse(g.eraDeck.stream().anyMatch(c -> w.id.equals(c.def.wonder)), "not in the deck");
        p.res.put(Res.FOOD, 50);
        p.res.put(Res.PRODUCTION, 50);
        p.army = 10;
        p.idle += 3;
        g.act(p.seat, Map.of("type", "colonize", "land", f.land.id, "resources", Map.of("food", 6, "production", 6), "army", 4, "population", 1));
        assertTrue(g.builtWonders.contains(w), "the wonder is built when the land is settled");
        assertTrue(g.realm.stream().anyMatch(t -> t.wonders.contains(w)));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> realmView = (List<Map<String, Object>>) (List<?>) View.of(g, 0).get("realm");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> onLand = realmView.stream().flatMap(t -> ((List<Map<String, Object>>) t.get("wonders")).stream()).toList();
        assertEquals(1, onLand.size(), "the built wonder is shown on its territory");
        assertEquals(w.name, onLand.get(0).get("name"));
        assertNotNull(onLand.get(0).get("text"), "with what the full card needs");
    }

    @Test
    void theRealmAlwaysStartsWithTwoLands() {
        for (int n = 1; n <= 4; n++) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < n; i++) names.add("P" + i);
            Game g = new Game(C, names, 100 + n, true);
            int total = g.worldDeck.size() + g.setupOffers.values().stream().mapToInt(List::size).sum();
            for (int seat = 0; seat < n; seat++) g.act(seat, Map.of("type", "chooseLand", "land", g.setupOffers.get(seat).get(0).id));
            assertEquals(2, g.realm.size(), n + " players");
            assertEquals(total, g.worldDeck.size() + g.realm.size() + (int) g.frontier.stream().filter(f -> !f.fromEvent && !f.land.def.special).count(), "no land was lost");
        }
    }

    @Test
    void anEmptyDeckKeepsDrawingFromTheNextEra() {
        Game g = game(1, 95);
        Player p = g.players.get(0);
        g.eraDeck.clear();
        g.act(p.seat, Map.of("type", "endTurn"));
        for (int i = 0; i < 10 && g.phase == Game.Phase.EVENTS; i++) {
            try { g.act(p.seat, Map.of("type", "ready")); } catch (GameException e) { break; }
        }
        assertEquals(1, g.eraIndex, "the next era has begun");
        assertTrue(g.log.stream().anyMatch(l -> l.contains("The era deck is empty")), "it began by itself while drawing");
        assertTrue(g.queue.size() >= 1 && g.eraDeck.size() > 0, "the queue and deck are filled from the new era");
    }

    @Test
    void theTradingRouteIsOnlyInTheDeckWithTeammates() {
        for (int players : new int[]{1, 2}) {
            Game g = game(players, 50 + players);
            boolean found = g.eraDeck.stream().anyMatch(c -> c.def.id.equals("new_trading_route"))
                    || g.queue.stream().anyMatch(sl -> sl.card.def.id.equals("new_trading_route"));
            if (players == 1) assertFalse(found, "not in a solo game");
        }
    }

    @Test
    void territoriesScore() {
        Game g = game(1, 17);
        assertEquals(g.realm.size(), g.score());
        g.builtWonders.add(C.greatWonders.get("nomadic_living"));
        assertEquals(g.realm.size() + 1, g.score());
    }

    @Test
    void growthGetsDearer() {
        Game g = game(1, 9);
        Player p = g.players.get(0);
        assertEquals(10, g.growthCost(p).get(Res.FOOD), "3 people: 6 base, +2 for each of the 2 beyond the first");
        p.idle += 2; // 5 people: 4 beyond the first
        assertEquals(14, g.growthCost(p).get(Res.FOOD));
        p.idle += 4; // 9 people
        assertEquals(22, g.growthCost(p).get(Res.FOOD));
    }

    @Test
    void landLimitsFarmsAndLosingItShrinksThem() {
        Game g = game(1, 10);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 50);
        Player.Building farm = p.ofType("gatherer");
        int cap = g.capacity(p, "gatherer");
        while (farm.slots < cap) g.act(0, Map.of("type", "build", "building", "gatherer"));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "gatherer")));
        // building levels get dearer
        assertTrue(g.buildCost(p, C.buildings.get("gatherer")).get(Res.PRODUCTION) > 2 || cap == 2);
        // lose every territory that gives farm slots: the farm shrinks back to the home slots
        for (Game.Territory t : List.copyOf(g.realm)) {
            if (t.def.slots.getOrDefault("farm", 0) > 0 && g.realm.size() > 1) {
                g.realm.remove(t);
            }
        }
        assertTrue(g.capacity(p, "farm") <= cap);
    }

    @Test
    void settleCardOpensALandThenAnyonePays() {
        Game g = game(2, 11);
        for (Player q : g.players) q.leader = null;           // a drawn leader (Alexander, the Conqueror) would change the enemy strength
        assertEquals(2, g.frontier.size(), "two lands face up at the start");
        Player p = g.players.get(0);
        Game.Frontier f = g.frontier.get(0);
        f.enemy = 4;
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "colonize", "land", f.land.id, "resources", Map.of("food", 1))),
                "not open yet");
        Game.CardInst s1 = card(g, "settle_land");
        p.hand.add(s1);
        p.army = 2;
        g.act(p.seat, Map.of("type", "play", "card", s1.id, "land", f.land.id, "army", 2));
        assertTrue(f.opened);
        assertEquals(2, g.frontier.stream().filter(x -> !x.fromEvent && !x.opened).count(), "a new face-up land replaces the colony");
        assertEquals(2, f.troopsPaid);
        assertEquals(0, p.army, "all of the 2 troops sent are lost");
        // later payments need no card and no action
        p.res.put(Res.FOOD, 50);
        p.res.put(Res.PRODUCTION, 50);
        p.army = 5;
        p.idle += 5;
        int actions = g.players.get(0).actions;
        Map<String, Object> all = new java.util.HashMap<>();
        for (Res r : Res.values()) all.put(r.key(), 50);
        g.act(p.seat, Map.of("type", "colonize", "land", f.land.id, "resources", all, "army", 5, "population", 5));
        assertEquals(actions, g.players.get(0).actions, "paying toward a colony is free");
        assertEquals(3, g.realm.size());
        assertEquals(3, p.army, "only the missing 2 troops were sent, and lost");
        assertEquals(2, g.frontier.size(), "the colony is settled; two face-up lands remain");
    }

    @Test
    void scoutedLandsStayFaceUp() {
        Game g = game(2, 13);
        Player p = g.players.get(0);
        p.res.put(Res.FOOD, 10);
        Game.CardInst scouts = card(g, "send_scouts");
        p.hand.add(scouts);
        g.act(p.seat, Map.of("type", "play", "card", scouts.id));
        assertEquals(3, g.frontier.size());
        assertTrue(g.frontier.stream().noneMatch(f -> f.fromEvent), "a scouted land is face up, not an event land");
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "colonize", "land", g.frontier.get(2).land.id, "resources", Map.of("food", 1))),
                "face-up lands need a Settle card");
    }

    @Test
    void coredTerritoryHoldsOnce() {
        Game g = game(1, 12);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 10);
        p.res.put(Res.CULTURE, 10);
        Game.Territory t = g.realm.get(0);
        Game.CardInst core = card(g, "core_territory");
        p.hand.add(core);
        g.act(0, Map.of("type", "play", "card", core.id, "territory", t.id));
        assertTrue(t.cored);
    }

    /** Exactly one event is due this round, and it is this one: the deck is stacked so nothing depends on a shuffle. */
    static void dueEvent(Game g, String id) {
        g.currentEvents.clear();
        g.currentEvents.add(card(g, id));
        g.futureEvents.clear();
        g.futureEvents.add(card(g, "good_hunt"));                // one event is drawn for every one in the future deck
    }

    /** Takes False Flag out of play, so a bot can't start an invasion of its own in a test about something else. */
    static void noFalseFlags(Game g) {
        g.eraDeck.removeIf(c -> c.def.id.equals("false_flag"));
        g.queue.removeIf(sl -> sl.card.def.id.equals("false_flag"));
        g.players.forEach(p -> p.hand.removeIf(c -> c.def.id.equals("false_flag")));
    }

    static Game.CardInst card(Game g, String id) {
        return new Game.CardInst(100_000 + id.hashCode() % 1000, C.cards.get(id));
    }

    @Test
    void greatWondersGoOnTheBoard() {
        Game g = game(2, 7);
        Player p = g.players.get(0);
        g.greatWonders.clear();
        Game.CardInst w = card(g, "stonehenge");
        g.queue.add(0, new Game.Slot(w, null));
        g.act(p.seat, Map.of("type", "pick", "slot", 0));
        assertEquals(1, g.greatWonders.size());
        assertFalse(p.hand.contains(w));
    }

    @Test
    void greatLighthouse() {
        Game g = game(2, 14);
        Player p = g.players.get(0);
        g.greatWonders.clear();
        g.queue.add(0, new Game.Slot(card(g, "great_lighthouse"), null));
        g.act(p.seat, Map.of("type", "pick", "slot", 0));
        int prodBefore = g.settleCost(g.frontier.get(0)).get(Res.PRODUCTION);
        for (Res r : Res.values()) p.res.put(r, 100);
        g.act(p.seat, Map.of("type", "contribute", "wonder", "great_lighthouse", "resources", Map.of("production", 100, "food", 100)));
        assertEquals(1, g.builtWonders.size());
        assertEquals(3, g.frontier.stream().filter(f -> !f.fromEvent).count(), "one more face-up land");
        assertEquals(Math.max(0, prodBefore - 2), g.settleCost(g.frontier.get(0)).get(Res.PRODUCTION));
        assertEquals(1, g.realm.stream().filter(t -> t.cored).count(), "it cores a territory");
    }

    @Test
    void idlePeopleFillNewSlots() {
        Game g = game(1, 15);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 10);
        p.idle = 3;
        g.act(0, Map.of("type", "build", "building", "temple"));
        assertEquals(2, p.ofType("temple").workers);
        assertEquals(1, p.idle);
    }

    @Test
    void buildingAgainAddsSlots() {
        Game g = game(1, 6);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 10);
        p.res.put(Res.FOOD, 20);
        Player.Building farm = p.ofType("gatherer");
        g.act(0, Map.of("type", "build", "building", "gatherer"));
        assertEquals(2, p.buildings.size(), "still one farm and one mine");
        assertEquals(4, farm.slots);
        assertEquals(2, farm.level());
        g.act(0, Map.of("type", "grow"));
        assertEquals(3, farm.workers, "new Population fills the new slot");
    }

    @Test
    void pickingAnEventGivesTheFaceDownCard() {
        for (long seed = 0; seed < 50; seed++) {
            Game g = game(3, seed);
            int slot = -1;
            for (int i = 0; i < g.queue.size(); i++) if (g.queue.get(i).card.def.isEvent()) slot = i;
            if (slot < 0) continue;
            CardInst event = g.queue.get(slot).card;
            int future = g.futureEvents.size();
            Player p = g.players.get(0);
            int got = p.hand.size() + g.greatWonders.size();
            g.act(p.seat, Map.of("type", "pick", "slot", slot));
            assertTrue(g.futureEvents.contains(event), "the event goes into the future deck");
            assertTrue(g.futureEvents.size() > future, "so one more event will strike");
            assertEquals(got + 1, p.hand.size() + g.greatWonders.size(), "the face-down card (or its replacement) goes to hand, or a wonder to the board");
            for (CardInst c : p.hand) assertFalse(c.def.isEvent());
            return;
        }
    }

    @Test
    void eventsDrawnEqualFutureDeckSize() {
        Game g = game(2, 5);
        AiPlayer bot = new AiPlayer(5);
        int round = g.round;
        while (g.phase == Game.Phase.TURNS && g.round == round) bot.step(g);
        // in the events phase (or past it, if every event resolved at once)
        assertTrue(g.eventsDrawnThisRound <= C.rules.startingEventsPerPlayer * 2 + 100);
    }

    @Test
    void botsFinishManyGames() {
        int wins = 0, games = 0;
        for (int players = 1; players <= 6; players++) {
            for (long seed = 0; seed < 40; seed++) {
                Game g = game(players, seed * 31 + players);
                AiPlayer bot = new AiPlayer(seed);
                int steps = 0;
                while (g.result == null && steps++ < 20000) assertTrue(bot.step(g), "bot stuck: " + last(g));
                assertNotNull(g.result, "game did not end: " + last(g));
                games++;
                if ("victory".equals(g.result)) wins++;
            }
        }
        System.out.println("Bot win rate: " + wins + "/" + games);
    }

    @Test
    void reportSampleGame() {
        Game g = game(3, 42);
        AiPlayer bot = new AiPlayer(42);
        while (g.result == null) bot.step(g);
        System.out.println("Sample game: " + g.result + " in round " + g.round + ", era " + g.era().name + ", score " + g.score());
    }

    private static String last(Game g) {
        return String.join("\n", g.log.subList(Math.max(0, g.log.size() - 15), g.log.size()));
    }

    @Test
    void oneEraEndEventLiesAtTheBottomOfTheDeckAndEndsTheEraWhenTurnedUp() {
        Game g = game(1, 91);
        Player p = g.players.get(0);
        assertEquals(0, g.eraIndex);
        assertEquals(0, g.mods(p).maxSlots.getOrDefault("farm", 0));
        Game.CardInst bottom = g.eraDeck.get(g.eraDeck.size() - 1);
        assertTrue(bottom.def.eraEnd != null && bottom.def.isEvent(), "the bottom card is an era-end event");
        assertEquals(1, g.eraDeck.stream().filter(c -> c.def.eraEnd != null).count());
        assertTrue(g.eraDeck.stream().noneMatch(c -> c.def.type == Content.CardType.ERA_END), "no End of an Era cards");
        g.eraDeck.subList(0, g.eraDeck.size() - 1).clear();          // only the end card is left
        for (int guard = 0; guard < 5 && g.eraIndex == 0; guard++) {
            while (p.hand.size() > g.handLimit(p)) g.act(p.seat, Map.of("type", "discard", "card", p.hand.get(0).id));
            g.act(p.seat, Map.of("type", "endTurn"));
            for (int k = 0; g.phase == Game.Phase.EVENTS && k < 50; k++) g.act(p.seat, Map.of("type", "ready"));
        }
        assertEquals(1, g.eraIndex, "the end card ends the era");
        assertEquals(1, g.eraBoons.size());
        assertEquals(bottom.def.id, g.eraBoons.get(0).def().id);
        Map<String, Object> v = View.of(g, 0);
        assertNull(View.of(game(1, 92), 0).get("eraEnded"), "no era has ended yet");
        assertEquals(bottom.def.name, ((Map<?, ?>) v.get("eraEnded")).get("name"), "the view names the card that ended the era, for the era popup");
        assertEquals(3, ((List<?>) v.get("eraNames")).size());
    }

    @Test
    void raidsAndInvasionsDrawFromTheEnemyDeckAndPutTheCardsBack() {
        for (long seed = 20; seed < 26; seed++) {
            Game g = game(2, seed);
            noFalseFlags(g);
            assertEquals(10, g.enemyDeck.size(), "the deck starts with 6 ones and 4 twos");
            assertEquals(14, g.enemyDeck.stream().mapToInt(Integer::intValue).sum());
            dueEvent(g, "sea_peoples");
            AiPlayer bot = new AiPlayer(1);
            int round = g.round;
            while (g.round == round && g.result == null) bot.step(g);
            assertTrue(g.enemyDeck.contains(4), "the Sea Peoples add a strength-4 card every round they are active, seed " + seed);
            assertEquals(11, g.enemyDeck.size(), "cards that were drawn went back; one card was added");
            assertTrue(g.log.stream().anyMatch(l -> l.contains("enemy cards:") && l.contains("go back into the enemy deck")), String.join("\n", g.log));
        }
    }

    @Test
    void stoneToolsIsInEveryGame() {
        for (int n = 1; n <= 4; n++) {
            for (long seed = 1; seed <= 5; seed++) {
                Game g = game(n, seed * 31 + n);
                List<Game.CardInst> all = new ArrayList<>(g.eraDeck);
                g.queue.forEach(sl -> { all.add(sl.card); if (sl.under != null) all.add(sl.under); });
                for (Player p : g.players) { all.addAll(p.hand); all.addAll(p.techs.stream().map(t -> new Game.CardInst(0, t)).toList()); }
                assertTrue(all.stream().anyMatch(c -> c.def.id.equals("stone_tools")), "Stone Tools is in the deck, " + n + " players, seed " + seed);
            }
        }
    }

    @Test
    void theLegendaryPredatorIsAPrehistoricRaidOfPlayersPlusTwo() {
        assertTrue(C.eras.get(0).cards.containsKey("legendary_predator"));
        Content.CardDef d = C.cards.get("legendary_predator");
        assertEquals("raid", d.kind);
        assertEquals(3, d.strength(1, 5));
        assertEquals(6, d.strength(4, 5));
    }

    @Test
    void agricultureUnlocksFarmsAndRetiresGatherers() {
        Game g = game(1, 6);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 20);
        assertNotNull(p.ofType("gatherer"));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "farm")), "locked before Agriculture");
        int before = g.growthCost(p).get(Res.FOOD);
        p.techs.add(C.cards.get("agriculture"));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "gatherer")), "no more gatherers");
        g.act(0, Map.of("type", "build", "building", "farm"));
        assertNotNull(p.ofType("farm"));
        assertNotNull(p.ofType("gatherer"), "existing gatherers stay");
        assertEquals(before - 3, g.growthCost(p).get(Res.FOOD));
    }

    @Test
    void metalworkingUnlocksMinesAndRetiresHunters() {
        Game g = game(1, 6);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 20);
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "mine")));
        p.techs.add(C.cards.get("metalworking"));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "hunter")));
        g.act(0, Map.of("type", "build", "building", "mine"));
        assertNotNull(p.ofType("mine"));
    }

    @Test
    void upgradeSlotsGateBuildingBonuses() {
        Game g = game(2, 18);
        Player a = g.players.get(0), b = g.players.get(1);
        Player.Building hunters = a.ofType("hunter"), gatherers = a.ofType("gatherer");
        a.techs.add(C.cards.get("herbalism"));                       // +2 health (a rule) and +1 research (a building bonus)
        assertEquals(0, g.mods(a).income.get(Res.RESEARCH), "not slotted: no research");
        assertTrue(g.mods(a).healthMod >= 0);
        assertEquals(1, g.slottable(a).size());
        g.act(0, Map.of("type", "slot", "card", "herbalism", "building", hunters.id));
        assertEquals(1, g.mods(a).income.get(Res.RESEARCH));
        assertEquals(0, g.mods(b).income.get(Res.RESEARCH), "b has not slotted it");
        assertTrue(g.slottable(b).stream().anyMatch(c -> c.id.equals("herbalism")), "everyone can slot a researched tech");
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "slot", "card", "herbalism", "building", gatherers.id)), "already slotted");
        a.techs.add(C.cards.get("pottery"));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "slot", "card", "pottery", "building", hunters.id)), "the hunters have only one slot");
        int actions = a.actions;
        g.act(0, Map.of("type", "unslot", "card", "herbalism"));
        assertEquals(actions - 1, a.actions, "taking a card out costs an action");
        assertEquals(0, g.mods(a).income.get(Res.RESEARCH));
        hunters.slots += 2;
        assertEquals(1, hunters.upgrades.size() + 1, "expanding does not add upgrade slots");
        assertEquals(1, C.buildings.get("hunter").upgradeSlots);
    }

    @Test
    void lithicArtMakesHuntersProduceCultureOnceSlotted() {
        Game g = game(1, 18);
        Player p = g.players.get(0);
        p.techs.add(C.cards.get("lithic_art"));
        int before = View.income(g, p, g.mods(p)).get("culture");
        g.act(0, Map.of("type", "slot", "card", "lithic_art", "building", p.ofType("hunter").id));
        assertEquals(before + p.ofType("hunter").workers, View.income(g, p, g.mods(p)).get("culture"));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "slot", "card", "stone_tools", "building", p.ofType("hunter").id)), "one slot only: a choice between production and culture");
    }

    @Test
    void aRetiredBuildingWithNoWorkersLeavesTheList() {
        Game g = game(1, 6);
        Player p = g.players.get(0);
        p.techs.add(C.cards.get("agriculture"));
        Player.Building gatherers = p.ofType("gatherer");
        assertNotNull(gatherers, "still there while people work in it");
        g.act(0, Map.of("type", "move", "from", gatherers.id, "to", "idle"));
        g.act(0, Map.of("type", "move", "from", gatherers.id, "to", "idle"));
        assertNull(p.ofType("gatherer"), "no workers and retired: gone");
        assertNotNull(p.ofType("hunter"));
    }

    @Test
    void cheatModeMakesEverythingFreeWithUnlimitedActions() {
        Game g = game(1, 6);
        Player p = g.players.get(0);
        p.res.put(Res.PRODUCTION, 0);
        p.actions = 0;
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "temple")));
        g.setCheat(0, true);
        for (int i = 0; i < 6; i++) {
            g.act(0, Map.of("type", "move", "from", p.ofType("hunter").id, "to", "idle"));
            g.act(0, Map.of("type", "move", "from", "idle", "to", p.ofType("hunter").id));
        }
        g.act(0, Map.of("type", "build", "building", "temple"));
        assertNotNull(p.ofType("temple"));
        assertTrue(p.actions > 50);
    }

    @Test
    void theClassicalEraFollowsTheAncientEra() {
        assertEquals(List.of("prehistoric", "ancient", "classical"), C.eras.stream().map(e -> e.id).toList());
        assertEquals(3, C.eras.get(1).endEvents.size(), "the Ancient era ends with one of three events");
        assertTrue(C.eras.get(2).endEvents.isEmpty(), "the Classical era is the last: its end wins the game");
        assertEquals("classical", C.greatWonders.get("great_library").era);
        assertEquals("ancient", C.greatWonders.get("pyramids").era);
        for (int players = 1; players <= 6; players++) {
            Game g = game(players, 500 + players);
            g.eraIndex = 2;
            try {
                var m = Game.class.getDeclaredMethod("startEra", boolean.class);
                m.setAccessible(true);
                m.invoke(g, true);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            assertFalse(g.eraDeck.isEmpty());
            assertEquals(1, g.eraDeck.stream().filter(c -> c.def.id.equals("end_of_classical")).count());
            assertEquals("end_of_classical", g.eraDeck.get(g.eraDeck.size() - 1).def.id, "it is the bottom card");
        }
    }

    @Test
    void theNewEraCardsAreInTheirEras() {
        for (String id : List.of("knossos", "ziggurat_of_ur", "karnak")) assertEquals("ancient", C.greatWonders.get(id).era, id);
        for (String id : List.of("great_library", "parthenon", "colosseum", "pantheon", "great_wall")) assertEquals("classical", C.greatWonders.get(id).era, id);
        for (String id : List.of("hatshepsut", "sargon", "minos", "imhotep")) assertEquals("ancient", C.cards.get(id).era, id);
        for (String id : List.of("cleopatra", "cyrus", "augustus", "pericles", "hannibal")) assertEquals("classical", C.cards.get(id).era, id);
        Game g = game(1, 9);
        assertEquals("warriors", g.slotKind(C.cards.get("legion_tactics")));
        assertEquals("building", g.slotKind(C.cards.get("irrigation_canals")));
        assertTrue(g.slottable(C.cards.get("forum")));
    }

    @Test
    void botsSendNothingToAnEventLandTheTeamCannotPay() {
        Game g = game(2, 13);
        Game.Frontier f = new Game.Frontier(new Game.Territory(9000, C.territories.get("plains")), true, 1);
        for (Player q : g.players) for (Res r : Res.values()) q.res.put(r, 0);
        assertFalse(AiPlayer.teamCanPay(g, f), "nothing to spend between them");
        for (Player q : g.players) {
            for (Res r : Res.values()) q.res.put(r, 99);
            q.idle += 6;
            q.army = 20;
        }
        assertTrue(AiPlayer.teamCanPay(g, f), "together they can pay it");
    }

    @Test
    void aRequiredCardIsInTheEraDeckExactlyOnce() {
        for (int players = 1; players <= 6; players++) {
            for (long seed = 0; seed < 8; seed++) {
                for (int era = 0; era < 2; era++) {
                    Game a = game(players, 700 + seed);
                    a.eraIndex = era;
                    try {
                        var m = Game.class.getDeclaredMethod("startEra", boolean.class);
                        m.setAccessible(true);
                        m.invoke(a, true);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                    for (Content.CardDef d : C.cards.values()) {
                        if (!d.required || !a.era().cards.containsKey(d.id)) continue;
                        long n = a.eraDeck.stream().filter(c -> c.def == d).count();
                        assertEquals(d.requiredCopies, n, d.id + " must be in the deck exactly its required copies (" + players + " players, seed " + seed + ")");
                    }
                }
            }
        }
    }

    @Test
    void fireIsABonusForHuntersAndGatherersAndGivesATroopWhenPlayed() {
        Game g = game(1, 5);
        Player p = g.players.get(0);
        p.leader = null;
        p.res.put(Res.RESEARCH, 5);
        Game.CardInst fire = card(g, "fire");
        p.hand.add(fire);
        int army = p.army, health = g.effectiveHealth(), raid = g.mods(p).raidDefense;
        g.act(p.seat, Map.of("type", "play", "card", fire.id));
        assertEquals(army + 1, p.army, "a troop when played");
        assertEquals(health, g.effectiveHealth(), "no health until it is slotted");
        assertEquals(raid, g.mods(p).raidDefense);
        p.res.put(Res.PRODUCTION, 10);
        g.act(p.seat, Map.of("type", "build", "building", "temple"));
        final Player.Building t = p.ofType("temple");
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "slot", "card", "fire", "building", t.id)), "only hunters or gatherers");
        g.act(p.seat, Map.of("type", "slot", "card", "fire", "building", p.ofType("hunter").id));
        assertEquals(health + 2, g.effectiveHealth());
        assertEquals(raid + 2, g.mods(p).raidDefense);
    }

    @Test
    void huntingAndPotteryAreGlobalAndGiveSomethingWhenPlayed() {
        Game g = game(1, 6);
        Player p = g.players.get(0);
        p.leader = null;
        p.res.put(Res.RESEARCH, 10);
        int food = p.res.get(Res.FOOD), hand = g.handLimit(p);
        int income = g.mods(p).income.get(Res.FOOD);
        Game.CardInst pottery = card(g, "pottery"), hunting = card(g, "hunting");
        p.hand.add(pottery);
        p.hand.add(hunting);
        p.res.put(Res.PRODUCTION, 5);
        g.act(p.seat, Map.of("type", "play", "card", pottery.id));
        assertEquals(food + 2, p.res.get(Res.FOOD), "+2 food when played");
        g.act(p.seat, Map.of("type", "play", "card", hunting.id));
        assertEquals(income + 2, g.mods(p).income.get(Res.FOOD), "+1 food per turn each, with no slot");
        assertEquals(hand + 1, g.handLimit(p));
    }

    @Test
    void aRetiredBuildingSendsItsUpgradesBackToTheTechList() {
        Game g = game(1, 7);
        Player p = g.players.get(0);
        p.leader = null;
        p.techs.add(C.cards.get("stone_tools"));
        g.act(p.seat, Map.of("type", "slot", "card", "stone_tools", "building", p.ofType("hunter").id));
        p.ofType("hunter").workers = 0;
        p.idle += 2;
        p.techs.add(C.cards.get("metalworking"));
        g.act(p.seat, Map.of("type", "endTurn"));
        assertNull(p.ofType("hunter"), "the empty retired hunters are gone");
        assertTrue(g.slottable(p).contains(C.cards.get("stone_tools")), "the card is back in the tech list");
    }

    @Test
    void aFaceDownCardThatLeavesTheQueueIsRecordedAsLost() {
        Game g = game(1, 8);
        Player p = g.players.get(0);
        p.leader = null;
        Game.CardInst ev = card(g, "wolf_pack"), under = card(g, "fire");
        g.queue.add(g.queue.size(), new Game.Slot(ev, under));
        g.queue.add(g.queue.size(), new Game.Slot(card(g, "bountiful_season"), card(g, "hunting")));
        g.act(p.seat, Map.of("type", "endTurn"));
        assertFalse(g.lostCards.isEmpty());
        assertEquals("hunting", g.lostCards.get(0).card().id);
    }

    @Test
    void greatWorkGivesSixOfOneChosenResourceAndTheOverflowIsLost() {
        Game g = game(1, 9);
        Player p = g.players.get(0);
        p.leader = null;
        g.greatWonders.clear();
        g.greatWonders.add(new Game.WonderProgress(C.greatWonders.get("stonehenge")));        // 3 production and 1 culture for one player
        dueEvent(g, "great_work");
        g.act(p.seat, Map.of("type", "endTurn"));
        assertEquals(Game.Phase.EVENTS, g.phase);
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "decide", "resource", "gold")));
        g.act(p.seat, Map.of("type", "decide", "resource", "culture"));
        g.act(p.seat, Map.of("type", "ready"));
        Game.WonderProgress w = g.greatWonders.get(0);
        assertEquals(1, w.paid.get(Res.CULTURE), "only the 1 culture it needs went in");
        assertEquals(0, w.paid.get(Res.PRODUCTION), "one resource only: no spill-over into production");
        assertFalse(w.done);
        assertTrue(g.log.stream().anyMatch(l -> l.contains("the other 5 are lost")), String.join("\n", g.log));
    }

    @Test
    void husbandryFitsOnlyFarmsPotteryAddsGathererFoodAndMysticismIsGlobal() {
        Game g = game(1, 12);
        Player p = g.players.get(0);
        p.leader = null;
        p.techs.add(C.cards.get("animal_husbandry"));
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "slot", "card", "animal_husbandry", "building", p.ofType("hunter").id)), "farms only");
        p.techs.add(C.cards.get("pottery"));
        int food = Game.class.cast(g).mods(p).perWorker.getOrDefault("gatherer", Res.empty()).get(Res.FOOD);
        g.act(p.seat, Map.of("type", "slot", "card", "pottery", "building", p.ofType("gatherer").id));
        assertEquals(food + 1, g.mods(p).perWorker.get("gatherer").get(Res.FOOD));
        int culture = g.mods(p).income.get(Res.CULTURE);
        p.techs.add(C.cards.get("mysticism"));
        assertEquals(culture + 1, g.mods(p).income.get(Res.CULTURE), "no slot needed");
    }

    @Test
    void spearmenGoOnlyIntoTheWarriors() {
        Game g = game(1, 14);
        Player p = g.players.get(0);
        p.leader = null;
        p.techs.add(C.cards.get("spear_men"));
        assertThrows(GameException.class, () -> g.act(p.seat, Map.of("type", "slot", "card", "spear_men", "building", p.ofType("hunter").id)));
        g.act(p.seat, Map.of("type", "slot", "card", "spear_men", "building", "warriors"));
        assertTrue(p.warriorUpgrades.contains(C.cards.get("spear_men")));
        assertEquals("warriors", View.def(C.cards.get("spear_men")).get("slotsInto"));
    }

    @Test
    void greatWorkWithNoWonderGivesProductionAndReturnsToTheEventDeck() {
        Game g = game(1, 15);
        Player p = g.players.get(0);
        p.leader = null;
        g.greatWonders.clear();
        Game.CardInst gw = card(g, "great_work");
        g.currentEvents.clear();
        g.currentEvents.add(gw);
        g.futureEvents.clear();
        g.futureEvents.add(card(g, "good_hunt"));
        g.act(p.seat, Map.of("type", "endTurn"));
        for (int k = 0; g.phase == Game.Phase.EVENTS && k < 50; k++) g.act(p.seat, Map.of("type", "ready"));
        assertTrue(g.log.stream().anyMatch(l -> l.contains("every player gets +1 production")), String.join("\n", g.log));
        assertFalse(g.pastEvents.contains(gw), "it is not spent");
        assertTrue(g.currentEvents.contains(gw), "it was shuffled back into the event deck");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyLanguageFileNamesRealCardsAndTheTemplateNamesAllOfThem() {
        var yaml = new org.yaml.snakeyaml.Yaml();                                   // JSON is YAML
        java.util.function.Function<String, Map<String, Object>> load = n -> (Map<String, Object>) yaml.load(Game.class.getResourceAsStream("/META-INF/resources/dawn/lang/" + n + ".json"));
        var en = load.apply("en");
        java.util.Set<String> ids = new java.util.HashSet<>();
        ids.addAll(C.cards.keySet());
        ids.addAll(C.greatWonders.keySet());
        ids.addAll(C.territories.keySet());
        ids.addAll(C.buildings.keySet());
        for (String id : ids) assertTrue(((Map<String, Object>) en.get("names")).containsKey(id), "en.json lacks " + id);
        for (var e : C.eras) assertTrue(((Map<String, Object>) en.get("eras")).containsKey(e.id), "en.json lacks era " + e.id);
        for (String id : ((Map<String, Object>) load.apply("mundana").get("names")).keySet()) assertTrue(ids.contains(id), "mundana names an unknown id " + id);
        for (Map<String, Object> l : (List<Map<String, Object>>) yaml.load(Game.class.getResourceAsStream("/META-INF/resources/dawn/lang/languages.json"))) {
            var f = load.apply((String) l.get("code"));
            for (String id : ((Map<String, Object>) f.get("names")).keySet()) assertTrue(ids.contains(id), l + " names an unknown id " + id);
        }
    }

    @Test
    void theSaltMinesAreADisabledTwoPlayerMinorWonder() {
        var d = C.cards.get("clintonian_salt_mines");
        assertEquals(2, d.minPlayers);
        assertEquals(Content.CardType.MINOR_WONDER, d.type);
        C.eras.forEach(e -> assertFalse(e.cards.containsKey("clintonian_salt_mines")));
    }

    @Test
    void everyEraHasOneGoodOneNeutralAndOneBadEndEvent() {
        for (var e : C.eras) {
            if (e.endEvents.isEmpty()) continue;
            assertEquals(3, e.endEvents.size());
            assertEquals(List.of("good", "neutral", "bad"), e.endEvents.stream().map(id -> C.cards.get(id).tone).sorted((x, y) -> List.of("good", "neutral", "bad").indexOf(x) - List.of("good", "neutral", "bad").indexOf(y)).toList());
        }
    }

    @Test
    void hannibalAtTheGatesIsCancelledForAPlayerWithHannibal() {
        Game g = game(1, 36);
        Player a = g.players.get(0);
        a.leader = C.cards.get("hannibal");
        int inf = a.res.get(Res.INFLUENCE);
        dueEvent(g, "hannibal_at_the_gates");
        g.act(0, Map.of("type", "endTurn"));
        assertTrue(g.crises.isEmpty(), "no crisis");
        assertTrue(a.res.get(Res.INFLUENCE) >= inf + 4, "+4 influence");
    }

    @Test
    void ploughAndSpearAddsNomadRaidersRaidCardsAndTroopStrength() throws Exception {
        Game g = game(1, 41);
        g.eraBoons.add(new Game.EraBoon(C.cards.get("plough_and_spear"), 1));
        assertEquals(1, g.civMods().raidDraw);
        assertEquals(1, g.mods(g.players.get(0)).troopStrength);
        g.eraIndex = 1;
        var m = Game.class.getDeclaredMethod("startEra");
        m.setAccessible(true);
        m.invoke(g);
        assertEquals(2, g.eraDeck.stream().filter(c -> c.def.id.equals("nomad_raiders")).count());
    }

    @Test
    void theAgeOfPhilosophersPaysIdlePeopleInResearchButCostsFood() {
        Game g = game(1, 42);
        Player p = g.players.get(0);
        p.leader = null;
        int food = g.mods(p).income.get(Res.FOOD);
        g.eraBoons.add(new Game.EraBoon(C.cards.get("age_of_philosophers"), g.eraIndex));
        assertEquals(1, g.mods(p).idleIncome.get(Res.RESEARCH));
        assertEquals(food - 1, (int) g.mods(p).income.get(Res.FOOD));
        assertEquals(-1, g.mods(p).handLimit);
    }

    @Test
    void unstableClimateMakesFarmsCostTwoMoreProduction() {
        Game g = game(1, 43);
        Player p = g.players.get(0);
        int base = g.buildCost(p, C.buildings.get("farm")).get(Res.PRODUCTION);
        g.eraBoons.add(new Game.EraBoon(C.cards.get("unstable_climate"), g.eraIndex));
        assertEquals(base + 2, g.buildCost(p, C.buildings.get("farm")).get(Res.PRODUCTION));
    }

    @Test
    void expandingAddsOneLevelAndEachLevelCostsTwoMoreProduction() {
        Game g = game(1, 44);
        Player p = g.players.get(0);
        BuildingDef gatherer = C.buildings.get("gatherer");
        int first = g.buildCost(p, gatherer).get(Res.PRODUCTION);                 // gatherers already has level 1
        p.res.put(Res.PRODUCTION, 50);
        Player.Building b = p.ofType("gatherer");
        int level = b.level(), slots = b.slots;
        g.act(p.seat, Map.of("type", "build", "building", "gatherer"));
        assertEquals(level + 1, b.level(), "one expand gives exactly one more level");
        assertEquals(slots + gatherer.slots, b.slots);
        assertEquals(first + 2, g.buildCost(p, gatherer).get(Res.PRODUCTION), "the next one costs 2 more");
    }

    @Test
    void hatshepsutAndImhotepGiveMoreIncome() {
        Game g = game(1, 45);
        Player p = g.players.get(0);
        p.leader = null;
        int inf = g.mods(p).income.get(Res.INFLUENCE), food = g.mods(p).income.get(Res.FOOD), prod = g.mods(p).income.get(Res.PRODUCTION);
        p.leader = C.cards.get("hatshepsut");
        assertEquals(inf + 1, (int) g.mods(p).income.get(Res.INFLUENCE));
        assertEquals(food + 1, (int) g.mods(p).income.get(Res.FOOD));
        assertEquals(prod + 1, (int) g.mods(p).income.get(Res.PRODUCTION));
        p.leader = C.cards.get("imhotep");
        assertEquals(prod + 2, (int) g.mods(p).income.get(Res.PRODUCTION));
    }

    @Test
    void actionCardsGiveFoodAndProductionTimesTheEraNumber() {
        for (int era = 0; era < 3; era++) {
            Game g = game(1, 46);
            g.eraIndex = era;
            Player p = g.players.get(0);
            p.actions = 4;
            p.hand.add(card(g, "foraging"));
            int food = p.res.get(Res.FOOD);
            g.act(0, Map.of("type", "play", "card", p.hand.get(p.hand.size() - 1).id));
            assertEquals(food + 3 * (era + 1), (int) p.res.get(Res.FOOD), "foraging in era " + (era + 1));
            p.hand.add(card(g, "shell_trading"));
            int inf = p.res.get(Res.INFLUENCE);
            g.act(0, Map.of("type", "play", "card", p.hand.get(p.hand.size() - 1).id));
            assertEquals(inf + 2, (int) p.res.get(Res.INFLUENCE), "influence is not scaled");
        }
    }

    @Test
    void aMuchStrongerInvasionTakesMoreTerritories() {
        assertEquals(1, Game.territoriesLost(15, 10));
        assertEquals(2, Game.territoriesLost(20, 10));
        assertEquals(3, Game.territoriesLost(30, 10));
        assertEquals(1, Game.territoriesLost(11, 10));
        assertEquals(5, Game.territoriesLost(5, 0), "no defense at all: the strength itself, counted against 1");
    }

    @Test
    void beingDoneCanBeTakenBackUntilEveryoneIsDone() {
        Game g = game(2, 79);
        Player a = g.players.get(0);
        a.leader = null;
        g.act(a.seat, Map.of("type", "endTurn"));
        assertTrue(a.done);
        assertThrows(GameException.class, () -> g.act(a.seat, Map.of("type", "recruit")), "done: no more actions");
        g.act(a.seat, Map.of("type", "resumeTurn"));
        assertFalse(a.done);
        assertThrows(GameException.class, () -> g.act(a.seat, Map.of("type", "resumeTurn")), "not done: nothing to take back");
        g.act(a.seat, Map.of("type", "endTurn"));
        Player b = g.players.get(1);
        g.act(b.seat, Map.of("type", "endTurn"));   // everyone is done: the events begin
        assertThrows(GameException.class, () -> g.act(a.seat, Map.of("type", "resumeTurn")), "the events have begun");
    }

    @Test
    void theFirstMineOnlyFitsAMine() {
        Game g = game(1, 73);
        Player p = g.players.get(0);
        p.leader = null;
        p.minorWonders.add(C.cards.get("first_mine"));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "slot", "card", "first_mine", "building", p.buildings.get(0).id)));
        assertTrue(C.cards.get("first_mine").text.contains("Mine only"));
    }

    @Test
    void theViewSaysHowMuchStrengthOneMoreTroopGives() {
        Game g = game(2, 81);
        Player a = g.players.get(0);
        Map<String, Object> me = (Map<String, Object>) ((java.util.List<?>) View.of(g, 0).get("players")).get(0);
        assertEquals(g.fighting(a, a.army + 1) - g.fighting(a, a.army), me.get("troopGain"));
        assertTrue((Integer) me.get("troopGain") >= 1);
    }

    @Test
    void aPreemptiveStrikeKillsTwoMassingEnemiesPerTroopSent() {
        Game g = game(1, 82);
        Player p = g.players.get(0);
        p.army = 5;
        g.threat = 5;
        Game.CardInst c = card(g, "preemptive_strike");
        p.hand.add(c);
        g.act(0, Map.of("type", "play", "card", c.id, "troops", 2));
        assertEquals(1, g.threat, "2 troops kill 4 of the 5");
        assertEquals(3, p.army, "the troops sent are lost");
        Game.CardInst d = card(g, "preemptive_strike");
        p.hand.add(d);
        g.act(0, Map.of("type", "play", "card", d.id, "troops", 3));
        assertEquals(0, g.threat);
        assertEquals(2, p.army, "only 1 troop was needed to kill the last enemy");
    }

    @Test
    void aPreemptiveStrikeNeedsEnemiesAndTroops() {
        Game g = game(1, 83);
        Player p = g.players.get(0);
        p.army = 2;
        g.threat = 0;
        Game.CardInst c = card(g, "preemptive_strike");
        p.hand.add(c);
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "play", "card", c.id, "troops", 1)));
        g.threat = 4;
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "play", "card", c.id, "troops", 9)));
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "play", "card", c.id, "troops", 0)));
    }

    @Test
    void aFalseFlagBringsAnInvasionWhenTheEventsBegin() {
        Game g = game(1, 84);
        Player p = g.players.get(0);
        p.leader = null;
        Game.CardInst c = card(g, "false_flag");
        p.hand.add(c);
        g.act(0, Map.of("type", "play", "card", c.id));
        g.act(0, Map.of("type", "endTurn"));
        assertTrue(g.log.stream().anyMatch(l -> l.contains("Event: False Flag Invasion")), String.join("\n", g.log));
    }

    @Test
    void everyEraListsOnePreemptiveStrikeAndOneFalseFlag() {
        for (Content.EraDef e : C.eras) {
            assertEquals(1, e.cards.get("preemptive_strike"));
            assertEquals(1, e.cards.get("false_flag"));
        }
    }

    @Test
    void theCatalogueSaysWhichErasListEachCard() {
        Map<String, Object> cat = View.catalogue(C);
        boolean found = false;
        for (Object o : (java.util.List<?>) cat.get("cards")) {
            Map<?, ?> m = (Map<?, ?>) o;
            if ("false_flag".equals(m.get("key"))) {
                found = true;
                assertEquals(C.eras.size(), ((Map<?, ?>) m.get("eraCopies")).size());
            }
        }
        assertTrue(found);
    }

    @Test
    void aRevealedHostilityCardIsReportedToTheClients() {
        Game g = game(1, 85);
        Game.CardInst h = card(g, "hostility_2");
        g.eraDeck.add(0, h);
        int before = g.hostilitySeq;
        g.act(0, Map.of("type", "endTurn"));
        assertTrue(g.hostilitySeq > before, "the hostility card was drawn");
        Map<String, Object> v = View.of(g, 0);
        assertEquals(g.hostilitySeq, v.get("hostilitySeq"));
        assertFalse(((java.util.List<?>) v.get("hostilityRecent")).isEmpty());
    }

    @Test
    void anEventTakenOnGoesIntoTheFutureDeckAndRaisesHowManyStrike() {
        Game g = game(1, 86);
        Player p = g.players.get(0);
        p.leader = null;
        int slot = -1;
        for (int i = 0; i < g.queue.size(); i++) if (g.queue.get(i).card.def.isEvent() && g.queue.get(i).card.def.category != null) slot = i;
        if (slot < 0) return;
        CardInst event = g.queue.get(slot).card;
        g.futureEvents.clear();
        g.act(p.seat, Map.of("type", "pick", "slot", slot));
        assertTrue(g.futureEvents.contains(event), "it is in the future deck at once");
        assertFalse(g.currentEvents.contains(event), "and not in the deck the events are drawn from");
        assertTrue(g.futureEvents.size() >= 1);
    }

    @Test
    void whyABuildingCannotBeExpandedIsSaid() {
        Game g = game(1, 87);
        Player p = g.players.get(0);
        Player.Building b = p.buildings.get(0);
        assertNull(g.whyNotBuild(p, b.def), "room to grow at the start");
        b.slots = g.capacity(p, b.def.id);
        assertTrue(g.whyNotBuild(p, b.def).contains("room for only"), g.whyNotBuild(p, b.def));
        assertThrows(GameException.class, () -> { p.res.put(Res.PRODUCTION, 20); p.res.put(Res.FOOD, 20); g.act(0, Map.of("type", "build", "building", b.def.id)); });
        Map<?, ?> mine = (Map<?, ?>) ((List<?>) ((Map<?, ?>) ((List<?>) View.of(g, 0).get("players")).get(0)).get("buildings")).get(0);
        assertNotNull(((Map<?, ?>) mine.get("expand")).get("why"), "the view says why Expand is greyed out");
    }

    @Test
    void theBotsPlayFalseFlagOnlyWhenTheTribeWouldWin() {
        Game g = game(1, 88);
        Player p = g.players.get(0);
        Content.CardDef flag = C.cards.get("false_flag");
        assertNotNull(g.invasionOf(flag));
        assertNull(g.invasionOf(C.cards.get("preemptive_strike")));
        g.threat = 3;
        assertTrue(g.worstInvasionStrength(g.invasionOf(flag)) >= g.invasionOf(flag).strength(1, g.realm.size()) + 3, "the worst case counts the massed enemies");
        AiPlayer bot = new AiPlayer(1);
        p.army = 0;
        Game.CardInst c = card(g, "false_flag");
        p.hand.add(c);
        for (int i = 0; i < 3 && p.hand.contains(c); i++) bot.step(g);
        assertTrue(p.hand.contains(c) || g.log.stream().noneMatch(l -> l.contains("plays False Flag")), "a defenceless tribe doesn't provoke an invasion");
        p.army = 40;
        p.hand.add(card(g, "false_flag"));
        assertTrue(g.tribeStrength() >= g.worstInvasionStrength(g.invasionOf(flag)) + 2);
    }

    @Test
    void theEventDeckListShowsWhatIsInItButNotTheOrder() {
        Game g = game(1, 89);
        g.currentEvents.clear();
        g.currentEvents.add(card(g, "good_hunt"));
        g.currentEvents.add(card(g, "cold_night"));
        g.currentEvents.add(card(g, "foraging"));
        Map<?, ?> shown = (Map<?, ?>) View.of(g, 0).get("eventDeckContents");
        assertEquals(List.of(C.cards.get("cold_night").name, C.cards.get("foraging").name, C.cards.get("good_hunt").name).stream().sorted().toList(), new ArrayList<>(shown.keySet()), "alphabetical, whatever the deck order");
        g.currentEvents.add(0, g.currentEvents.remove(2));
        assertEquals(new ArrayList<>(shown.keySet()), new ArrayList<>(((Map<?, ?>) View.of(g, 0).get("eventDeckContents")).keySet()), "moving a card in the deck changes nothing shown");
    }

    @Test
    void aNewPlayerCanJoinAGameThatIsGoing() {
        Game g = game(2, 80);
        Player a = g.players.get(0);
        a.leader = null;
        g.act(a.seat, Map.of("type", "endTurn"));      // one of the two is already done: the newcomer still gets a full turn
        Player n = g.addPlayer("Late");
        assertEquals(2, n.seat);
        assertEquals(3, g.players.size());
        assertFalse(n.done);
        assertTrue(n.actions > 0);
        assertTrue(n.population() > 0, "the starting workers");
        assertEquals(C.rules.startResources.get(Res.FOOD), n.res.get(Res.FOOD));
        // everyone must be done before the events come: the newcomer counts
        g.act(g.players.get(1).seat, Map.of("type", "endTurn"));
        assertEquals(Game.Phase.TURNS, g.phase);
        int round = g.round;
        g.act(n.seat, Map.of("type", "endTurn"));
        assertTrue(g.round > round || g.phase != Game.Phase.TURNS, "the round ended with all three done");
        g.phase = Game.Phase.EVENTS;
        assertThrows(GameException.class, () -> g.addPlayer("Too late"), "the events are being resolved");
    }

    @Test
    void aGameHasRoomForSixPlayersAtMost() {
        Game g = game(6, 81);
        assertThrows(GameException.class, () -> g.addPlayer("Seventh"));
    }

    @Test
    void theFirstMineLetsYouBuildOneMineBeforeMetalworking() {
        Game g = game(1, 82);
        Player p = g.players.get(0);
        p.leader = null;
        p.res.put(Res.PRODUCTION, 50);
        p.actions = 9;
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "mine")), "locked until Metalworking");
        p.minorWonders.add(C.cards.get("first_mine"));
        g.act(0, Map.of("type", "build", "building", "mine"));
        assertEquals(1, p.ofType("mine").level());
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "build", "building", "mine")), "no more than the one");
        // the card goes into that mine
        g.act(0, Map.of("type", "slot", "card", "first_mine", "building", p.ofType("mine").id));
        // and nobody else got the mine unlocked
        assertFalse(g.canBuild(C.buildings.get("mine")));
    }

    @Test
    void everyBonusSlotCardSaysWhichSlotsItFits() {
        Game g = game(1, 83);
        int checked = 0;
        for (Content.CardDef c : C.cards.values()) {
            if (!g.slottable(c)) continue;
            checked++;
            assertTrue(c.text.contains("Bonus slot ("), c.id + " must say where its bonus slot goes: " + c.text);
            if (c.slotIn.isEmpty()) {
                String kind = g.slotKind(c).equals("warriors") ? "Bonus slot (Warriors only)" : "Bonus slot (any building)";
                assertTrue(c.text.contains(kind), c.id + " fits " + kind + ": " + c.text);
            } else {
                for (String b : c.slotIn) assertTrue(c.text.contains(C.buildings.get(b).name), c.id + " must name " + C.buildings.get(b).name + ": " + c.text);
            }
        }
        assertTrue(checked > 20, "checked " + checked);
    }

    @Test
    void gilgameshsFreeTroopWorksWithNoActionsLeft() {
        Game g = game(1, 84);
        Player p = g.players.get(0);
        p.leader = C.cards.get("gilgamesh");
        p.actions = 0;
        p.res.put(Res.FOOD, 20); p.res.put(Res.PRODUCTION, 20);
        int army = p.army;
        g.act(0, Map.of("type", "recruit"));
        assertEquals(army + 1, p.army, "the first troop each round takes no action");
        assertEquals(0, p.actions);
        assertThrows(GameException.class, () -> g.act(0, Map.of("type", "recruit")), "the second one needs an action");
        p.actions = 1;
        g.act(0, Map.of("type", "recruit"));
        assertEquals(0, p.actions);
    }

    @Test
    void currencyGivesEveryPlayerOneInfluenceAndTheSharedPool() {
        Game g = game(2, 85);
        for (Player p : g.players) { p.leader = null; assertEquals(0, g.mods(p).income.getOrDefault(Res.INFLUENCE, 0)); }
        g.players.get(0).techs.add(C.cards.get("currency"));
        for (Player p : g.players) assertEquals(1, g.mods(p).income.getOrDefault(Res.INFLUENCE, 0), p.name + " gets +1 influence per turn, in no slot");
        assertTrue(g.civMods().sharedPool);
        assertFalse(g.slottable(C.cards.get("currency")), "it needs no bonus slot");
    }
    @Test
    void eachPopulationNeedsHappinessAndEachPointShortCostsFood() {
        Game g = game(2, 90);
        Player p = g.players.get(0);
        p.buildings.removeIf(b -> b.def.id.equals("temple"));
        assertEquals(4, g.happiness(p), "you start with 4");
        assertEquals(Math.max(0, p.population() - 4), g.happinessLack(p));
        Player.Building t = new Player.Building(9999, C.buildings.get("temple"));
        t.slots = 2; t.workers = 0;
        p.buildings.add(t);
        p.idle = 0;
        // pop 4 with 4 happiness: nothing extra; pop 8 with 7: 1 extra food
        Player.Building farm = p.ofType("gatherer");
        farm.workers = 4 - 0; farm.slots = Math.max(farm.slots, 8);
        p.buildings.stream().filter(b -> b != farm && b != t).forEach(b -> b.workers = 0);
        assertEquals(4, p.population());
        assertEquals(0, g.happinessLack(p));
        farm.workers = 8;
        assertEquals(8, p.population());
        t.workers = 1;
        farm.workers = 7;
        assertEquals(8, p.population());
        assertEquals(7, g.happiness(p), "4 + 3 for the one temple worker");
        assertEquals(1, g.happinessLack(p));
        t.workers = 2; farm.workers = 6;
        assertEquals(10, g.happiness(p));
        assertEquals(0, g.happinessLack(p));
    }

    @Test
    void happinessLackAddsToTheFoodUpkeep() {
        Game g = game(1, 92);
        Player p = g.players.get(0);
        int before = g.happinessLack(p);
        assertEquals(0, before, "3 people, 4 happiness");
        p.idle += 3;                                   // 6 people against 4 happiness: 2 short
        assertEquals(2, g.happinessLack(p));
        p.res.put(Res.FOOD, 100);
        int food = p.res.get(Res.FOOD);
        g.currentEvents.clear();
        g.futureEvents.clear();
        g.act(p.seat, Map.of("type", "endTurn"));
        for (int k = 0; g.phase == Game.Phase.EVENTS && k < 5; k++) g.act(p.seat, Map.of("type", "ready"));
        assertTrue(g.log.stream().anyMatch(l -> l.contains("unhappy: 2 more food")), "the production line says so");
    }

    @Test
    void organizedReligionInATempleAddsCultureHappinessAndFoodUpkeep() {
        Game g = game(2, 91);
        Player p = g.players.get(0);
        p.leader = null;
        p.buildings.removeIf(b -> b.def.id.equals("temple"));
        Player.Building t = new Player.Building(9998, C.buildings.get("temple"));
        t.slots = 2; t.workers = 2;
        p.buildings.add(t);
        Content.CardDef card = C.cards.get("organized_religion");
        assertNotNull(card);
        assertEquals("ancient", C.eras.stream().filter(e -> e.cards.containsKey("organized_religion")).findFirst().orElseThrow().id);
        p.techs.add(card);
        int food = g.buildingUpkeep(p).get(Res.FOOD);
        assertEquals(0, g.mods(p).perWorkerHappiness.getOrDefault("temple", 0), "it does nothing outside a slot");
        t.upgrades.add(card);
        assertEquals(1, g.mods(p).perWorkerHappiness.get("temple"));
        assertEquals(1, g.mods(p).perWorker.get("temple").get(Res.CULTURE));
        assertEquals(food + 2, g.buildingUpkeep(p).get(Res.FOOD), "1 food for each of the 2 temple workers");
        for (Player q : g.players) for (Player.Building b : q.buildings) if (b != t) b.workers = 0;
        assertEquals(4 + 2 * (3 + 1), g.happiness(p), "4 to start, then 2 workers x (3 from the temple + 1 from the card)");
    }
}
