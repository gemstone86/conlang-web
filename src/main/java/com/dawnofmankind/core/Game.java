package com.dawnofmankind.core;

import com.dawnofmankind.core.Content.BuildingDef;
import com.dawnofmankind.core.Content.CardDef;
import com.dawnofmankind.core.Content.CardType;
import com.dawnofmankind.core.Content.EraDef;
import com.dawnofmankind.core.Content.TerritoryDef;
import com.dawnofmankind.core.Content.WonderDef;
import com.dawnofmankind.core.Effects.Mods;
import com.dawnofmankind.core.Player.Building;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One game of Dawn of Mankind: the whole state and every rule. Not thread-safe; the caller (a room) serialises calls.
 *
 * <p>A round: <b>production</b> (automatic), then each player's <b>turn</b> in seat order from the First Player (a
 * free blind draw, then up to 4 actions), then the <b>events</b> phase (draw as many events from the current event
 * deck as the future deck holds, resolve each with a response window, shuffle the future deck in), then the <b>end of
 * round</b> (remove cards from the bottom of the queue, refill it, check the era, pass First Player on).
 */
public final class Game {

    public enum Phase { SETUP, TURNS, EVENTS, STARVATION, OVER }

    /** One physical card. */
    public static final class CardInst {
        public final int id;
        public final CardDef def;

        CardInst(int id, CardDef def) {
            this.id = id;
            this.def = def;
        }
    }

    /** A queue slot: a face-up card, and for events the face-down card placed under it. */
    public static final class Slot {
        public final CardInst card;
        public CardInst under;
        /** Taken during the round: the slot stays empty (nothing slides down) until the end of the round. */
        public boolean taken;

        Slot(CardInst card, CardInst under) {
            this.card = card;
            this.under = under;
        }
    }

    /** A great wonder the team is building: what has been paid and by whom. */
    public static final class WonderProgress {
        public final WonderDef def;
        public final EnumMap<Res, Integer> paid = Res.empty();
        public final Map<Integer, EnumMap<Res, Integer>> bySeat = new LinkedHashMap<>();
        public boolean done;
        /** The seat of the player who brought the wonder to the board (-1: nobody). */
        public int owner = -1;

        WonderProgress(WonderDef def) {
            this.def = def;
        }
    }

    /** A territory of the shared realm (or one waiting on the frontier). Great wonders stand in a territory. */
    public static final class Territory {
        public final int id;
        public final TerritoryDef def;
        public final List<WonderDef> wonders = new ArrayList<>();
        /** A cored territory is not lost to a broken invasion: it loses its core status instead. */
        public boolean cored;
        /** The Wondrous Land: a great wonder that is built here the moment the land is settled. */
        public WonderDef pendingWonder;

        Territory(int id, TerritoryDef def) {
            this.id = id;
            this.def = def;
        }
    }

    /**
     * A land that can be settled. Face-up lands (2 from the start, plus any turned up by Send Scouts) stay until
     * settled or removed by an event, and are paid toward with Settle cards; payments stay on the land. A land found by
     * an event must be settled at once, in that event's response window (anyone, free), or it is discarded with
     * everything sent.
     */
    public static final class Frontier {
        public final Territory land;
        public final boolean fromEvent;
        /** For lands found by an event: that event card (the land is discarded when it resolves). */
        public final int eventCard;
        public int enemy;
        public final EnumMap<Res, Integer> paid = Res.empty();
        public int troopsPaid, settlersPaid;
        /** A colony: a face-up land opened by a Settle card; anyone can pay toward it (1 action each). Its face-up spot is refilled. */
        public boolean opened;
        public final Map<Integer, EnumMap<Res, Integer>> bySeat = new LinkedHashMap<>();

        Frontier(Territory land, boolean fromEvent, int eventCard) {
            this.land = land;
            this.fromEvent = fromEvent;
            this.eventCard = eventCard;
        }
    }

    /** A crisis in effect: it acts again every round until it runs out or its condition is met. */
    public static final class ActiveCrisis {
        public final CardInst card;
        public int roundsDone;

        ActiveCrisis(CardInst card) {
            this.card = card;
        }
    }

    /** A raid or invasion a crisis sends, waiting to be resolved like an event. */
    private record Attack(CardInst card, int target, int strength) {}

    /** The event being resolved and the players' responses to it. */
    public static final class Pending {
        public final CardInst event;
        /** Target seat for one-player events, else -1. */
        public final int target;
        public final int strength;
        /** The enemy cards drawn for this raid or invasion (their strengths); the rest of the strength is fixed. */
        public final List<Integer> enemyCards = new ArrayList<>();
        public final Map<Integer, Boolean> ready = new LinkedHashMap<>();
        public final Map<Integer, Integer> troops = new LinkedHashMap<>();
        public final List<String> responses = new ArrayList<>();
        public int defenseBonus, healthBonus;
        public boolean halve, cancel;
        public Boolean accept;
        /** Great Work: the resource the players chose for the gift (none: the kind a wonder needs most). */
        public Res giftChoice;
        /** Sent by a crisis, not drawn from the event deck. */
        boolean fromCrisis;

        Pending(CardInst event, int target, int strength) {
            this.event = event;
            this.target = target;
            this.strength = strength;
        }
    }

    public final Content content;
    public final List<Player> players = new ArrayList<>();
    private final Random rng;
    private int nextId = 1;

    public Phase phase = Phase.TURNS;
    /** Players who must choose which of their people starve: seat → how many (the round waits for them). */
    public final Map<Integer, Integer> starving = new LinkedHashMap<>();
    public int round = 1;
    public int eraIndex = 0;
    public int firstPlayer = 0;
    /** Seconds the queue can be picked from after a round starts (0 = no limit); changeable during play. */
    public int pickSeconds = 90;
    public long roundStartedAt;
    public boolean picksLocked;
    public int stability, health;
    /** Enemies massing from hostility cards; the next invasion adds them to its strength. */
    public int threat;
    /** The last few hostility cards revealed (newest last), for the clients to show them being drawn; {@link #hostilitySeq} counts all of them. */
    public final List<CardInst> hostilityRecent = new ArrayList<>();
    public int hostilitySeq;
    /** The enemy deck: each number is the strength of one card. Raids and invasions draw from it; the cards are shuffled back after. */
    public final List<Integer> enemyDeck = new ArrayList<>();

    public final List<CardInst> eraDeck = new ArrayList<>();
    public final List<Slot> queue = new ArrayList<>();
    public final List<CardInst> currentEvents = new ArrayList<>();
    /** Events that came into play since the last ones, face down: as many events as it holds are drawn from the current deck, then it is shuffled into it. */
    public final List<CardInst> futureEvents = new ArrayList<>();
    public final List<CardInst> pastEvents = new ArrayList<>();
    public final List<CardInst> persistentEvents = new ArrayList<>();
    public final List<CardInst> crisisPile = new ArrayList<>();
    public final List<ActiveCrisis> crises = new ArrayList<>();
    private final List<Attack> attacks = new ArrayList<>();
    public final List<WonderProgress> greatWonders = new ArrayList<>();
    public final List<WonderDef> builtWonders = new ArrayList<>();
    public final EnumMap<Res, Integer> pool = Res.empty();
    public final List<Territory> worldDeck = new ArrayList<>();
    public final List<Territory> realm = new ArrayList<>();
    /** Standing trading routes: every round `from` pays `give` and `to` receives `get`. */
    public record Route(int from, int to, EnumMap<Res, Integer> give, EnumMap<Res, Integer> get) { }
    /** Every trading card (and a Great Trade Route) in play: {@code host >= 0} in that player's trade slot, else in its owner's unused pile. */
    public static final class Trade {
        public final int id, owner, option;
        public int host = -1;
        public final CardDef def;
        Trade(int id, int owner, CardDef def, int option) { this.id = id; this.owner = owner; this.def = def; this.option = option; }
    }
    public final List<Trade> trades = new ArrayList<>();
    private int tradeSeq;
    /** Pop-ups for one player (Betrayal: someone is stealing from you). */
    public record Alert(int seq, int seat, String text) { }
    public final List<Alert> alerts = new ArrayList<>();
    /** A Betrayal: every round the owner gains {@code get} and the host loses {@code lose}. */
    public record Steal(int owner, int host, EnumMap<Res, Integer> get, EnumMap<Res, Integer> lose) { }

    /** The standing trading routes, from the trade cards that sit in a trade slot. */
    public List<Route> routes() {
        List<Route> out = new ArrayList<>();
        for (Trade t : trades) {
            if (t.host < 0) continue;
            for (Map<String, Object> e : t.def.effects) if (e.containsKey("trade")) {
                Map<String, Object> o = Y.map(((List<?>) e.get("trade")).get(t.option));
                out.add(new Route(t.owner, t.host, Res.parse(o.get("give")), Res.parse(o.get("get"))));
            }
        }
        return out;
    }

    public List<Steal> steals() {
        List<Steal> out = new ArrayList<>();
        for (Trade t : trades) {
            if (t.host < 0) continue;
            for (Map<String, Object> e : t.def.effects) if (e.containsKey("steal")) {
                Map<String, Object> o = Y.map(((List<?>) e.get("steal")).get(t.option));
                out.add(new Steal(t.owner, t.host, Res.parse(o.get("get")), Res.parse(o.get("lose"))));
            }
        }
        return out;
    }

    /** The trade in a player's trade slot, or null. */
    public Trade hosted(int seat) {
        for (Trade t : trades) if (t.host == seat) return t;
        return null;
    }
    /** A face-down card that was lost when its event left the queue untaken. */
    public record LostCard(int seq, String event, CardDef card) { }
    public final List<LostCard> lostCards = new ArrayList<>();
    /** Great Work found no great wonder to help: the card goes back into the future events instead of going to the past events. */
    private boolean greatWorkReturns;
    public final List<Frontier> frontier = new ArrayList<>();

    private List<CardInst> drawn = new ArrayList<>();
    private int drawnIndex;
    public Pending pending;
    public int eventsDrawnThisRound;
    private boolean eraEnding;
    /** The era-end event at the bottom of the era deck (not in the last era): turned up, it ends the era. */
    private CardInst eraEndCard;
    /** End-of-era cards placed on the queue in this era; the era-end event strikes when the last one is. */
    private int endCardsPlaced;
    /** The era-end events in force: their effects last through the era after the one they ended. */
    public final List<EraBoon> eraBoons = new ArrayList<>();

    public record EraBoon(CardDef def, int era) {}

    /** How many end-of-era cards have been turned up in this era so far. */
    public int endCardsTurnedUp() {
        return endCardsPlaced;
    }

    public String result; // null, "victory" or "defeat"
    public String endReason;
    public final List<String> log = new ArrayList<>();
    public long version;

    /** Setup: each player is offered 2 lands and keeps 1 as the start of the realm (seat -> the lands offered). */
    public final Map<Integer, List<Territory>> setupOffers = new LinkedHashMap<>();
    private int startEvents;
    private final List<Territory> setupChosen = new ArrayList<>(), setupReturned = new ArrayList<>();

    public Game(Content content, List<String> names, long seed) {
        this(content, names, seed, false);
    }

    /** With {@code chooseLands}, the game starts in a setup phase where every player picks one of two lands. */
    public Game(Content content, List<String> names, long seed, boolean chooseLands) {
        if (names.isEmpty() || names.size() > 6) throw new GameException("A game needs 1 to 6 players.");
        this.content = content;
        this.rng = new Random(seed);
        this.seed = seed;
        Content.Rules r = content.rules;
        r.enemyDeck.forEach((strength, n) -> { for (int i = 0; i < n; i++) enemyDeck.add(strength); });
        for (TerritoryDef t : content.territories.values()) {
            if (!t.special) for (int i = 0; i < t.copies; i++) worldDeck.add(new Territory(nextId++, t));
        }
        Collections.shuffle(worldDeck, rng);
        if (!chooseLands) {
            for (int i = 0; i < r.startTerritories && !worldDeck.isEmpty(); i++) realm.add(worldDeck.remove(0));
            refillLands();
        }
        for (int i = 0; i < names.size(); i++) players.add(newPlayer(i, names.get(i)));
        stability = r.startStability;
        health = r.startHealth;
        for (String id : content.crisisCards) crisisPile.add(inst(content.cards.get(id)));
        Collections.shuffle(crisisPile, rng);
        List<CardInst> start = new ArrayList<>();
        content.startingEvents.forEach((id, copies) -> {
            for (int i = 0; i < copies; i++) start.add(inst(content.cards.get(id)));
        });
        Collections.shuffle(start, rng);
        int n = Math.min(start.size(), r.startingEventsPerPlayer * players.size());
        currentEvents.addAll(start.subList(0, n));
        startEvents = n;
        if (chooseLands) {
            for (Player p : players) {
                List<Territory> offer = new ArrayList<>();
                for (int i = 0; i < 2 && !worldDeck.isEmpty(); i++) offer.add(worldDeck.remove(0));
                setupOffers.put(p.seat, offer);
            }
            phase = Phase.SETUP;
            log("Each player is offered two lands and keeps one to start with.");
            return;
        }
        beginGame();
    }

    /** A player with the starting resources, buildings and workers. */
    private Player newPlayer(int seat, String name) {
        Content.Rules r = content.rules;
        Player p = new Player(seat, name);
        r.startResources.forEach((k, v) -> p.res.put(k, v));
        r.startWorkers.forEach((bid, workers) -> {
            Building b = addBuilding(p, content.buildings.get(bid));
            b.workers = Math.min(b.slots, workers);
            p.idle += workers - b.workers;
        });
        return p;
    }

    /**
     * A new player joins a game that is already going, with the starting resources, buildings and workers, at the
     * start of the table's turns (or while the lands are chosen). While the events are being resolved there is no room
     * for a newcomer: they can join once the next round begins.
     */
    public Player addPlayer(String name) {
        if (result != null) throw new GameException("The game is over.");
        if (players.size() >= 6) throw new GameException("This game is full (6 players).");
        if (phase != Phase.TURNS && phase != Phase.SETUP) throw new GameException("The events are being resolved. Try again in a moment, when the next round begins.");
        Player p = newPlayer(players.size(), name);
        players.add(p);
        if (phase == Phase.SETUP) {
            List<Territory> offer = new ArrayList<>();
            for (int i = 0; i < 2 && !worldDeck.isEmpty(); i++) offer.add(worldDeck.remove(0));
            setupOffers.put(p.seat, offer);
        } else {
            p.actions = Math.max(1, content.rules.actionsPerTurn + mods(p).actionsPerTurn);
            p.turnSeq++;
        }
        log(name + " joins the game" + (phase == Phase.SETUP ? "." : " in round " + round + ", with a fresh start: the starting resources, buildings and workers."));
        version++;
        return p;
    }

    private void beginGame() {
        log("The tribes gather in a land of " + String.join(" and ", realm.stream().map(t -> t.def.name).toList())
                + ". " + plural(startEvents, "event") + " wait in the event deck.");
        startEra();
        startRound();
    }

    /** A player keeps one of the two lands offered; when everyone has, the game begins (the other lands go back in the world deck). */
    private void chooseLand(Player p, Map<String, Object> a) {
        if (phase != Phase.SETUP) throw new GameException("The lands have been chosen.");
        List<Territory> offer = setupOffers.get(p.seat);
        if (offer == null) throw new GameException("You have already chosen your land.");
        int id = Y.i(a, "land", -1);
        Territory pick = offer.stream().filter(t -> t.id == id).findFirst().orElseThrow(() -> new GameException("Choose one of the two lands offered."));
        offer.remove(pick);
        setupChosen.add(pick);
        setupReturned.addAll(offer);
        setupOffers.remove(p.seat);
        log(p.name + " picks the " + pick.def.name + ".");
        if (setupOffers.isEmpty()) {
            // the realm starts with 2 of the chosen lands (more are drawn from the deck if fewer were chosen);
            // all the other lands go back on top of the land deck in random order
            Collections.shuffle(setupChosen, rng);
            int keep = Math.min(2, setupChosen.size());
            realm.addAll(setupChosen.subList(0, keep));
            List<Territory> rest = new ArrayList<>(setupChosen.subList(keep, setupChosen.size()));
            rest.addAll(setupReturned);
            Collections.shuffle(rest, rng);
            worldDeck.addAll(0, rest);
            while (realm.size() < 2 && !worldDeck.isEmpty()) realm.add(worldDeck.remove(0));
            refillLands();
            beginGame();
        }
    }

    // ------------------------------------------------------------------------------------------------ setup & eras

    public EraDef era() {
        return content.eras.get(eraIndex);
    }

    private CardInst inst(CardDef d) {
        return new CardInst(nextId++, d);
    }

    public int queueSize() {
        int n = players.size();
        return n + content.rules.queueExtra + Math.max(0, n - 2);      // above 2 players, 1 more card for every extra player
    }

    private void startEra() {
        startEra(false);
    }

    /** Builds the era's deck; unless {@code keepQueue}, the queue is cleared and filled from it. */
    private void startEra(boolean keepQueue) {
        EraDef e = era();
        eraDeck.clear();
        // the era's cards, sorted by kind; the deck takes a set number of each kind (rules: eraDeck, per player count)
        Map<String, List<CardInst>> pools = new LinkedHashMap<>();
        e.cards.forEach((id, copies) -> {
            CardDef d = content.cards.get(id);
            if (d.minPlayers > players.size()) return;                 // e.g. trading needs a teammate
            String kind = d.eraTrigger ? "era_trigger" : d.type.name().toLowerCase();
            for (int i = 0; i < copies; i++) pools.computeIfAbsent(kind, k -> new ArrayList<>()).add(inst(d));
        });
        List<CardInst> triggers = new ArrayList<>();
        content.rules.eraDeck.forEach((kind, n) -> {
            List<CardInst> pool = pools.getOrDefault(kind, List.of());
            int want = n[0] + n[1] * players.size();
            // great wonders and hostility cards come at most once each; other kinds go round again if the pool is short
            boolean cycle = !kind.equals("great_wonder") && !kind.equals("hostility");
            List<CardInst> picked = new ArrayList<>(), bag = new ArrayList<>();
            // required cards (the Markets tech) are always in the deck, one copy each
            for (CardInst c : pool) if (c.def.required && picked.stream().noneMatch(x -> x.def == c.def)) for (int k = 0; k < c.def.requiredCopies; k++) picked.add(inst(c.def));
            boolean bagUsed = false;
            while (picked.size() < want && !pool.isEmpty()) {
                if (bag.isEmpty()) {
                    if (bagUsed && !cycle) break;
                    bagUsed = true;
                    for (CardInst c : pool) if (!c.def.required) bag.add(inst(c.def));      // required cards are already in, once
                    if (bag.isEmpty()) break;
                    Collections.shuffle(bag, rng);
                }
                picked.add(bag.remove(bag.size() - 1));
            }
            if (kind.equals("era_trigger")) triggers.addAll(picked); else eraDeck.addAll(picked);
        });
        for (EraBoon b : eraBoons)                                    // an era-end event can add cards to this deck (Plough and Spear)
            if (b.era() == eraIndex) for (Map<String, Object> ef : b.def().effects)
                if (ef.containsKey("eraDeckAdd")) Y.map(ef.get("eraDeckAdd")).forEach((id, n) -> {
                    for (int i = 0; i < Y.toInt(n); i++) eraDeck.add(inst(content.cards.get(String.valueOf(id))));
                });
        Collections.shuffle(eraDeck, rng);
        eraEndCard = null;
        if (eraIndex + 1 < content.eras.size() && !e.endEvents.isEmpty()) {          // one of the era-end events lies at the very bottom of the deck
            eraEndCard = inst(content.cards.get(e.endEvents.get(rng.nextInt(e.endEvents.size()))));
        }
        // era-trigger events go into the bottom part of the deck: they can end the era early, but not at once
        for (CardInst t : triggers) {
            int from = eraDeck.size() * (100 - content.rules.eraTriggerBottomShare) / 100;
            eraDeck.add(from + rng.nextInt(eraDeck.size() - from + 1), t);
        }
        if (eraEndCard != null) eraDeck.add(eraEndCard);
        if (!keepQueue) {
            queue.clear();
            refillQueue();
        }
        log("The " + e.name + " era begins. Era deck: " + eraDeck.size() + " cards.");
    }

    private void advanceEra() {
        advanceEra(false);
    }

    /** Ends the era and starts the next; {@code keepQueue}: the cards in the queue stay (the deck ran out while drawing). */
    private void advanceEra(boolean keepQueue) {
        eraEnding = false;
        for (WonderProgress w : greatWonders) {
            if (w.done) continue;
            w.bySeat.forEach((seat, paid) -> paid.forEach((r, v) -> players.get(seat).res.merge(r, v / 2, Integer::sum)));
            log(w.def.name + " was not finished" + (Res.isZero(w.paid) ? "." : "; half of what was paid is returned."));
        }
        greatWonders.removeIf(w -> !w.done);
        if (eraIndex + 1 >= content.eras.size()) {
            end("victory", "The civilization endured to the end of the " + era().name + " era.");
            return;
        }
        log("The " + era().name + " era ends.");
        for (Player p : players) {
            if (p.leader != null) log(p.leader.name + " leaves with the era.");
            p.leader = null;
            p.pendingLeader = null;
            p.hand.removeIf(c -> c.def.type == CardType.LEADER);
        }
        // an era's trigger event only ends its own era: leftovers are retired
        for (List<CardInst> deck : List.of(currentEvents, futureEvents)) {
            for (CardInst c : List.copyOf(deck)) {
                if (c.def.eraTrigger) {
                    deck.remove(c);
                    pastEvents.add(c);
                }
            }
        }
        eraIndex++;
        eraBoons.removeIf(b -> b.era() < eraIndex);
        endCardsPlaced = 0;
        startEra(keepQueue);
    }

    // ------------------------------------------------------------------------------------------------ round flow

    private void startRound() {
        log("— Round " + round + " (" + era().name + ") —");
        starving.clear();
        beginTurns();
    }

    /** Production comes at the end of the round, once everyone is done and before the events, so resources can still be spent on them. */
    private void endOfTurns() {
        starving.clear();
        production();
        if (checkDefeat()) return;
        if (!starving.isEmpty()) {
            phase = Phase.STARVATION;
            log("Some people must starve: " + starving.keySet().stream().map(i -> players.get(i).name).toList() + " choose who.");
            return;
        }
        startEvents();
    }

    /** Whether a player has a real choice of who starves: people in more than one place (idle, or in different buildings). */
    private boolean canChooseWhoStarves(Player p, int n) {
        long places = (p.idle > 0 ? 1 : 0) + p.buildings.stream().filter(b -> b.workers > 0).count();
        return places > 1 && p.population() > n;
    }

    /** {"type":"starve","lose":{"idle":1,"<building id>":2}}: who of your people starves (the numbers must add up). */
    private void starve(Player p, Map<String, Object> a) {
        Integer need = starving.get(p.seat);
        if (phase != Phase.STARVATION || need == null) throw new GameException("No one of yours has to starve now.");
        Map<String, Object> lose = Y.map(a.get("lose"));
        int total = 0;
        for (Map.Entry<String, Object> e : lose.entrySet()) {
            int n = Y.toInt(e.getValue());
            if (n < 0) throw new GameException("Amounts can't be negative.");
            total += n;
            int have = "idle".equals(e.getKey()) ? p.idle : p.buildings.stream().filter(b -> String.valueOf(b.id).equals(e.getKey())).mapToInt(b -> b.workers).findFirst().orElse(-1);
            if (have < 0) throw new GameException("You have no such building.");
            if (n > have) throw new GameException("You don't have that many there.");
        }
        if (total != need) throw new GameException("Choose exactly " + need + " " + (need == 1 ? "person" : "people") + ".");
        boolean had = p.population() > 0;
        for (Map.Entry<String, Object> e : lose.entrySet()) {
            int n = Y.toInt(e.getValue());
            if ("idle".equals(e.getKey())) p.idle -= n;
            else p.buildings.stream().filter(b -> String.valueOf(b.id).equals(e.getKey())).findFirst().ifPresent(b -> b.workers -= n);
        }
        log(p.name + " loses " + need + " Population to starvation.");
        starving.remove(p.seat);
        if (had && p.population() == 0) {
            stability--;
            log(p.name + "'s people are gone. Stability -1 (now " + stability + ").");
            addCrisis("random");
        }
        starvationDone();
    }

    private void starvationDone() {
        if (!starving.isEmpty() || phase != Phase.STARVATION) return;
        if (checkDefeat()) return;
        startEvents();
    }

    /** A player's happiness: the starting amount plus what their working people in temples (and the cards in them) make. Each Population needs 1. */
    public int happiness(Player p) {
        Mods m = mods(p);
        int h = content.rules.startHappiness;
        for (Building b : p.buildings) h += (b.def.happiness + m.perWorkerHappiness.getOrDefault(b.def.id, 0)) * working(p, b);
        return h;
    }

    /** How many points of happiness the player is short: each costs 1 more food of upkeep every round. */
    public int happinessLack(Player p) {
        return Math.max(0, p.population() - happiness(p));
    }

    private void production() {
        Mods anyone = civMods();
        for (Player p : players) {
            Mods m = mods(p);
            EnumMap<Res, Integer> gain = Res.empty();
            for (Building b : p.buildings) {
                int w = working(p, b);
                b.def.perWorker.forEach((r, v) -> gain.merge(r, v * w, Integer::sum));
                EnumMap<Res, Integer> bonus = m.perWorker.get(b.def.id);
                if (bonus != null) bonus.forEach((r, v) -> gain.merge(r, v * w, Integer::sum));
            }
            m.income.forEach((r, v) -> gain.merge(r, v, Integer::sum));
            m.idleIncome.forEach((r, v) -> gain.merge(r, v * p.idle, Integer::sum));
            int wonderUpkeep = wonderUpkeep(p);
            if (wonderUpkeep > 0) gain.merge(Res.PRODUCTION, -wonderUpkeep, Integer::sum);
            EnumMap<Res, Integer> running = buildingUpkeep(p);               // e.g. the Market: 1 food and 1 production
            for (Res r : Res.values()) if (r != Res.FOOD && running.get(r) > 0) gain.merge(r, -running.get(r), Integer::sum);
            gain.forEach((r, v) -> p.res.put(r, Math.max(0, p.res.get(r) + v)));
            int lack = happinessLack(p);                                       // each point of happiness short costs 1 more food
            int upkeep = p.population() * content.rules.foodUpkeepPerPop + troopUpkeep(p) + running.get(Res.FOOD) + lack;
            int food = p.res.get(Res.FOOD);
            String msg = p.name + " produces " + Res.describe(gain)
                    + (wonderUpkeep > 0 ? " (after " + wonderUpkeep + " production upkeep for wonders of earlier eras)" : "")
                    + (!Res.isZero(running) ? " (building upkeep " + Res.describe(running) + ")" : "")
                    + (lack > 0 ? " (unhappy: " + lack + " more food, happiness " + happiness(p) + " for " + p.population() + " Population)" : "") + "; feeds " + p.population() + " Population.";
            if (food >= upkeep) {
                p.res.put(Res.FOOD, food - upkeep);
            } else {
                p.res.put(Res.FOOD, 0);
                int starve = (int) Math.ceil((upkeep - food) / (double) Math.max(1, content.rules.foodUpkeepPerPop));
                msg += " Not enough food: " + starve + " Population starve. Stability -1.";
                stability--;
                if (p.away || !canChooseWhoStarves(p, starve)) losePopulation(p, starve);
                else starving.put(p.seat, starve);
            }
            log(msg);
        }
        for (Steal s : steals()) {                        // a Betrayal: the thief gains, the victim loses (never below nothing)
            Player thief = players.get(s.owner()), victim = players.get(s.host());
            s.get().forEach((x, v) -> thief.res.merge(x, v, Integer::sum));
            s.lose().forEach((x, v) -> victim.res.put(x, Math.max(0, victim.res.get(x) - v)));
            log("Betrayal: " + thief.name + " gets " + Res.describe(s.get()) + " and " + victim.name + " loses " + Res.describe(s.lose()) + ".");
        }
        for (Route r : routes()) {                        // trading routes run once everyone has produced; a payer who can't afford it skips the round
            Player from = players.get(r.from()), to = players.get(r.to());
            boolean can = Arrays.stream(Res.values()).allMatch(x -> from.res.get(x) >= r.give().get(x));
            if (!can) {
                log(from.name + " cannot afford the trading route to " + to.name + " this round.");
                continue;
            }
            r.give().forEach((x, v) -> from.res.merge(x, -v, Integer::sum));
            r.get().forEach((x, v) -> to.res.merge(x, v, Integer::sum));
            log("Trading route: " + from.name + " pays " + Res.describe(r.give()) + ", " + to.name + " gets " + Res.describe(r.get()) + ".");
        }
        // a leader like Ramses makes every unfinished great wonder grow by itself
        for (Player p : players) {
            if (p.leader == null) continue;
            int n = p.leader.effects.stream().filter(e -> e.containsKey("wonderGrowth")).mapToInt(e -> Y.toInt(e.get("wonderGrowth"))).sum();
            if (n <= 0) continue;
            for (WonderProgress w : List.copyOf(greatWonders)) {
                if (w.done) continue;
                EnumMap<Res, Integer> need = w.def.cost(players.size()), add = Res.empty();
                for (Res r : Res.values()) if (need.get(r) > 0) add.put(r, Math.min(n, need.get(r) - w.paid.get(r)));
                if (Res.isZero(add)) continue;
                add.forEach((r, v) -> w.paid.merge(r, v, Integer::sum));
                log(p.leader.name + ": " + w.def.name + " grows by " + Res.describe(add) + ".");
                if (w.paid.equals(need)) completeWonder(w, p, -1);
            }
        }
        for (CardInst e : persistentEvents) {
            for (Map<String, Object> eff : e.def.ongoing) {
                if ("stability".equals(Effects.key(eff))) {
                    stability += Y.toInt(eff.get("stability"));
                    log(e.def.name + ": Stability " + Y.toInt(eff.get("stability")) + " (now " + stability + ").");
                }
            }
        }
        if (anyone.sharedPool && !Res.isZero(anyone.poolIncome)) {
            anyone.poolIncome.forEach((r, v) -> pool.merge(r, v, Integer::sum));
            log("The shared pool gains " + Res.describe(anyone.poolIncome) + ".");
        }
    }

    /** Every player starts the round at once: their actions, and one blind card each from the era deck. */
    private void beginTurns() {
        phase = Phase.TURNS;
        snapshot("start of round " + round + " (before cards are drawn)");
        picksLocked = false;
        roundStartedAt = System.currentTimeMillis();
        for (Player p : players) {
            p.actions = Math.max(1, content.rules.actionsPerTurn + mods(p).actionsPerTurn);
            p.done = false;
            p.freeRecruitUsed = false;
            p.turnEvents = 0;
            CardInst c = drawFromEraDeck(p);
            p.turnDraw = c;
            p.turnSeq++;
            log(p.name + " draws" + (c == null ? " nothing (the era deck is empty)." : " a card."));
        }
        for (Player p : players) if (p.away) endRoundFor(p);
    }

    /** Milliseconds left to pick cards (-1: no limit, 0: closed). */
    public long pickLeftMillis() {
        if (picksLocked) return 0;
        if (pickSeconds <= 0) return -1;
        return Math.max(0, roundStartedAt + pickSeconds * 1000L - System.currentTimeMillis());
    }

    /** Called every few seconds: closes the queue when the pick time is over. Returns true if something changed. */
    public boolean tick() {
        if (result != null || phase != Phase.TURNS || picksLocked || pickSeconds <= 0) return false;
        if (pickLeftMillis() > 0) return false;
        picksLocked = true;
        log("The time to pick cards is over: the queue is closed until the next round.");
        version++;
        return true;
    }

    /** {"type":"pickTime","seconds":n}: the time to pick cards each round (0 = no limit). */
    private void pickTime(Map<String, Object> a) {
        int sec = Y.i(a, "seconds", pickSeconds);
        if (sec < 0 || sec > 3600) throw new GameException("Pick time is 0 (no limit) to 3600 seconds.");
        pickSeconds = sec;
        picksLocked = sec > 0 && pickLeftMillis() <= 0;
        log("Time to pick cards: " + (sec == 0 ? "no limit" : sec + " seconds") + " each round" + (picksLocked ? " (already over this round)." : "."));
    }

    /** An event goes face down into the future deck: it raises how many events strike, and joins the current deck once they have. */
    private void intoFutureDeck(CardInst c) {
        futureEvents.add(c);
    }

    /** Draws for a player: events go face down into the future deck and the player draws again. Returns the card kept, or null. */
    private CardInst drawFromEraDeck(Player p) {
        CardInst c;
        while ((c = nextCard()) != null) {
            if (c.def.isEvent()) {
                intoFutureDeck(c);
                p.turnEvents++;
                log(p.name + " drew an event; it goes face down into the future deck.");
                continue;
            }
            take(p, c);
            return c;
        }
        return null;
    }

    /** A player is done with the round (the hand is kept to its limit); when everyone is, the events come. */
    private void endRoundFor(Player p) {
        if (p.away) while (p.hand.size() > handLimit(p)) p.hand.remove(p.hand.size() - 1);
        if (p.pendingLeader != null) {                  // undecided: the current great person stays
            log(p.name + " keeps " + p.leader.name + ".");
            p.pendingLeader = null;
        }
        p.done = true;
        log(p.name + " is done for the round.");
        if (phase == Phase.TURNS && players.stream().allMatch(x -> x.done)) endOfTurns();
    }

    private void startEvents() {
        phase = Phase.EVENTS;
        int n = Math.min(futureEvents.size(), currentEvents.size());
        drawn = new ArrayList<>(currentEvents.subList(0, n));
        currentEvents.subList(0, n).clear();
        eventsDrawnThisRound = n;
        drawnIndex = 0;
        log(plural(futureEvents.size(), "event") + " in the future deck: " + plural(n, "event") + " drawn from the current event deck (" + currentEvents.size() + " left).");
        for (ActiveCrisis c : List.copyOf(crises)) tickCrisis(c);
        if (checkDefeat()) return;
        openNextEvent();
    }

    private void openNextEvent() {
        while (result == null) {
            Attack attack = attacks.isEmpty() ? null : attacks.remove(0);
            if (attack == null && drawnIndex >= drawn.size()) {
                finishEvents();
                return;
            }
            CardInst e = attack != null ? attack.card() : drawn.get(drawnIndex);
            CardDef d = e.def;
            int target = -1;
            if ("one".equals(d.target) || "raid".equals(d.kind) || "opportunity".equals(d.kind)) target = rng.nextInt(players.size());
            if (attack != null && attack.target() >= 0) target = attack.target();
            int strength;
            List<Integer> cards = List.of();
            if (attack != null && attack.strength() > 0) strength = attack.strength();
            else if ("raid".equals(d.kind) && d.drawsBase >= 0) {
                int n = d.drawsBase + d.drawsPerEra * (eraIndex + 1) + civMods().raidDraw;
                cards = drawEnemies(n, d.name + " draws " + n + " enemy cards");
                strength = cards.stream().mapToInt(Integer::intValue).sum();
            } else if ("invasion".equals(d.kind)) {
                cards = drawEnemies(threat, threat + " massed enemies join " + d.name);
                strength = d.strength(players.size(), realm.size()) + cards.stream().mapToInt(Integer::intValue).sum() + civMods().invasionStrength;
            } else strength = d.strength(players.size(), realm.size());
            pending = new Pending(e, target, strength);
            pending.enemyCards.addAll(cards);
            pending.fromCrisis = attack != null;
            for (Player p : players) pending.ready.put(p.seat, p.away);
            log("Event: " + d.name + (target >= 0 ? " (" + players.get(target).name + ")" : "") + " — " + d.text);
            // a land found by this event is shown now, so the team can pay for it before the event resolves
            applyImmediate(d.effects.stream().filter(x -> x.containsKey("discover")).toList(), players, null, 1.0, false);
            if (!needsResponses()) {
                // nobody can respond: it resolves at once, but every player is shown what happened
                CardInst shown = pending.event;
                int tg = pending.target;
                collect = new ArrayList<>();
                resolvePending();
                Notice n = new Notice(++noticeSeq, shown, tg, collect);
                collect = null;
                notices.add(n);
                while (notices.size() > 30) notices.remove(0);
                continue;
            }
            return;
        }
    }

    /** True if anyone can do something about the pending event; otherwise it resolves at once. */
    private boolean needsResponses() {
        CardDef d = pending.event.def;
        if (frontier.stream().anyMatch(f -> f.eventCard == pending.event.id)) return true;
        if ("invasion".equals(d.kind)) return players.stream().anyMatch(p -> !p.away && p.army - p.committed > 0)
                || anyResponseCard(d);
        if ("opportunity".equals(d.kind)) return !players.get(pending.target).away;
        if (d.effects.stream().anyMatch(e -> e.containsKey("wonderGift")) && nearestWonder(null) != null && players.stream().anyMatch(p -> !p.away)) return true;      // Great Work: the players choose the resource
        return anyResponseCard(d);
    }

    private boolean anyResponseCard(CardDef event) {
        for (Player p : players) {
            if (p.away) continue;
            for (CardInst c : p.hand) if (responds(c.def, event)) return true;
        }
        return false;
    }

    private static boolean responds(CardDef card, CardDef event) {
        return card.type == CardType.RESPONSE
                && (card.respondsTo.contains("any") || card.respondsTo.contains(event.category) || card.respondsTo.contains(event.id));
    }

    private void finishEvents() {
        pending = null;
        if (!futureEvents.isEmpty()) {
            currentEvents.addAll(futureEvents);
            log(plural(futureEvents.size(), "event") + " from the future deck shuffled into the current deck.");
            futureEvents.clear();
            Collections.shuffle(currentEvents, rng);
        }
        endRound();
    }

    /** The player whose leader has this lasting effect (the first, if several do). */
    private Player leaderWith(String effect) {
        for (Player p : players) {
            if (p.leader != null && p.leader.effects.stream().anyMatch(e -> e.containsKey(effect))) return p;
        }
        return null;
    }

    /** Once a building type is retired (gatherers after Agriculture) and nobody works in it or has a card in it, it is gone from the list. */
    /** Admin cheat mode on or off for a seat: resources and actions are topped up so everything is free. */
    public void setCheat(int seat, boolean on) {
        Player p = players.get(seat);
        p.cheat = on;
        topUpCheat(p);
        log(p.name + " (admin) turns cheat mode " + (on ? "on" : "off") + ".");
        version++;
    }

    private void topUpCheat(Player p) {
        if (!p.cheat) return;
        for (Res r : Res.values()) if (p.res.get(r) < 99) p.res.put(r, 99);
        if (p.actions < 99) p.actions = 99;
    }

    private void pruneRetired() {
        Mods m = civMods();
        for (Player p : players) {
            for (Building b : List.copyOf(p.buildings)) {
                if (!m.retired.contains(b.def.id) || b.workers != 0) continue;
                for (CardDef c : b.upgrades) log(c.name + " goes back to " + p.name + "'s techs: the " + b.def.name + " is no more.");
                p.buildings.remove(b);
            }
        }
    }

    private void endRound() {
        pruneRetired();
        // the last k slots leave (an empty one costs nothing); then the gaps close up and the queue is refilled
        int k = Math.min(queue.size(), content.rules.removedPerRound(players.size()));
        for (int i = 0; i < k; i++) {
            Slot s = queue.remove(queue.size() - 1);
            if (s.taken) continue;
            if (s.card.def.isEvent()) {
                intoFutureDeck(s.card);
                log(s.card.def.name + " leaves the bottom of the queue and goes to the future deck.");
                Player teller = leaderWith("eventUnder");
                String tellerLeader = teller == null ? null : teller.leader.name;      // an era could end while cards are drawn
                CardInst under = s.under;
                if (under != null && teller == null) {
                    lostCards.add(new LostCard(lostCards.size() + 1, s.card.def.name, under.def));
                    log("The face-down card under " + s.card.def.name + " is lost: " + under.def.name + ".");
                }
                if (teller != null && under != null) {
                    while (under != null && under.def.isEvent()) {
                        intoFutureDeck(under);
                        log("The face-down card was another event; it goes face down into the future deck.");
                        under = nextCard();
                    }
                    if (under != null) {
                        log(tellerLeader + ": " + teller.name + " gets the face-down card.");
                        take(teller, under);
                    }
                }
            } else if (s.card.def.type == CardType.ACTION && leaderWith("actionsToHand") != null) {
                Player mother = leaderWith("actionsToHand");
                mother.hand.add(s.card);
                log(s.card.def.name + " leaves the bottom of the queue; " + mother.name + " takes it (" + mother.leader.name + ").");
            } else {
                log(s.card.def.name + " leaves the bottom of the queue.");
            }
        }
        queue.removeIf(sl -> sl.taken);
        refillQueue();
        for (Player p : players) p.committed = 0;
        // in the last era the game goes on after the era deck runs out, until the queue is empty at the end of a round
        boolean lastEra = eraIndex + 1 >= content.eras.size();
        if (eraEnding || (eraDeck.isEmpty() && (!lastEra || queue.isEmpty()))) {
            if (!eraEnding) log(lastEra ? "The queue is empty and the era deck is exhausted." : "The era deck is exhausted.");
            advanceEra();
            if (result != null) return;
        }
        round++;
        startRound();
    }

    private void refillQueue() {
        while (queue.size() < queueSize()) {
            CardInst c = nextFromEraDeck();
            if (c == null) break;
            if (c.def.type == CardType.ERA_END) {                  // turned up onto the queue; it can't be taken
                queue.add(0, new Slot(c, null));
                endCardPlaced(c);
                continue;
            }
            CardInst under = c.def.isEvent() ? nextCard() : null;
            queue.add(0, new Slot(c, under));
        }
    }

    /**
     * Takes the top card of the era deck. Hostility cards never stay anywhere: as soon as one is revealed it adds
     * its enemies to the threat massing against the realm, and the next card is taken.
     */
    private CardInst nextCard() {
        CardInst c;
        while ((c = nextFromEraDeck()) != null) {
            if (c.def.type != CardType.ERA_END) return c;
            queue.add(0, new Slot(c, null));               // an end card drawn some other way still goes onto the queue
            endCardPlaced(c);
            if (result != null) return null;
        }
        return null;
    }

    /** The last era's end card is turned up: the civilization has endured, and the game is won at the end of the round. */
    private void endCardPlaced(CardInst c) {
        log(c.def.name + " is turned up on the queue.");
        endCardsPlaced = 0;
        eraEnding = true;
        log("The " + era().name + " era draws to its close.");
    }

    private CardInst nextFromEraDeck() {
        while (true) {
            if (eraDeck.isEmpty()) {
                // the deck ran out: drawing goes on in the next era (in the last era there is nothing more to draw)
                if (result != null || eraIndex + 1 >= content.eras.size()) return null;
                log("The era deck is empty: the " + content.eras.get(eraIndex + 1).name + " era begins and its cards are drawn.");
                advanceEra(true);
                if (eraDeck.isEmpty()) return null;
            }
            CardInst c = eraDeck.remove(0);
            if (c == eraEndCard) {                            // the bottom card: this event ends the era
                eraEndCard = null;
                log("THE ERA ENDS: " + c.def.name + " — " + c.def.text);
                eraBoons.add(new EraBoon(c.def, eraIndex + 1));
                pastEvents.add(c);
                advanceEra(true);
                if (result != null) return null;
                continue;
            }
            if (c.def.type != CardType.HOSTILITY) return c;
            int n = c.def.effects.stream().filter(e -> e.containsKey("hostility")).mapToInt(e -> Y.toInt(e.get("hostility"))).sum();
            threat += n;
            pastEvents.add(c);
            hostilityRecent.add(c);
            hostilitySeq++;
            if (hostilityRecent.size() > 6) hostilityRecent.remove(0);
            log("HOSTILITY: " + c.def.name + " — +" + n + " enemies massing (now " + threat + "). The next invasion brings them.");
        }
    }

    // ------------------------------------------------------------------------------------------------ actions

    /** Runs one player action. Throws {@link GameException} if it isn't allowed; then nothing has changed. */
    public void act(int seat, Map<String, Object> a) {
        if (!journalOn) {
            doAct(seat, a);
            return;
        }
        Player pl = seat >= 0 && seat < players.size() ? players.get(seat) : null;
        Map<String, Object> e = entry("action");
        e.put("seat", seat);
        e.put("player", pl == null ? null : pl.name);
        e.put("do", new LinkedHashMap<>(a));
        if (pl != null) {
            e.put("actionsBefore", pl.actions);
            e.put("resourcesBefore", View.res(pl.res));
        }
        try {
            doAct(seat, a);
            e.put("ok", true);
        } catch (RuntimeException ex) {
            e.put("ok", false);
            e.put("error", ex.getMessage());
            journal.add(e);
            throw ex;
        }
        if (pl != null) {
            e.put("actionsAfter", pl.actions);
            e.put("resourcesAfter", View.res(pl.res));
        }
        journal.add(e);
    }

    private void doAct(int seat, Map<String, Object> a) {
        if (result != null) throw new GameException("The game is over.");
        if (seat < 0 || seat >= players.size()) throw new GameException("Not a player in this game.");
        String type = Y.s(a, "type", "");
        Player p = players.get(seat);
        topUpCheat(p);
        switch (type) {
            // free, at any time
            case "deposit" -> deposit(p, a);
            case "withdraw" -> withdraw(p, a);
            case "discard" -> discard(p, a);
            // event responses
            case "respond" -> respond(p, a);
            case "troops" -> troops(p, a);
            case "decide" -> decide(p, a);
            case "ready" -> ready(p);
            case "leader" -> chooseLeader(p, a);
            case "removeBonus" -> removeBonus(p, a);
            case "slot" -> slot(p, a);                 // free
            case "place" -> place(p, a);               // free: a trading card into a player's trade slot
            case "chooseLand" -> chooseLand(p, a);
            case "colonize" -> colonize(p, a);
            case "starve" -> starve(p, a);
            case "contribute" -> { myTurn(p); contribute(p, a); }          // paying toward a great wonder is free
            // turn
            case "endTurn" -> {
                myTurn(p);
                int limit = handLimit(p);
                if (p.hand.size() > limit) throw new GameException("Discard down to " + limit + " cards before you are done.");
                endRoundFor(p);
            }
            case "resumeTurn" -> {
                // being done can be taken back until everyone is done (then the events begin)
                if (phase != Phase.TURNS) throw new GameException("The round is over: the events have begun.");
                if (!p.done) throw new GameException("You are not done for the round.");
                p.done = false;
                log(p.name + " is not done after all, and keeps playing.");
            }
            case "pickTime" -> pickTime(a);
            default -> {
                myTurn(p);
                boolean free = type.equals("recruit") && !p.freeRecruitUsed && mods(p).freeRecruit > 0;   // a leader's free troop
                if (!free && p.actions <= 0) throw new GameException("No actions left. You can be done for the round.");
                switch (type) {
                    case "unslot" -> unslot(p, a);
                    case "unplace" -> unplace(p, a);
                    case "replace" -> replace(p, a);
                    case "move" -> move(p, a);
                    case "build" -> build(p, a);
                    case "pick" -> pick(p, a);
                    case "play" -> play(p, a);
                    case "grow" -> grow(p, a);
                    case "recruit" -> recruit(p);
                    case "giveCards" -> giveCards(p, a);
                    case "cleanse" -> cleanse(p, a);
                    default -> throw new GameException("Unknown action: " + type);
                }
                if (!free) p.actions--;
            }
        }
        for (Player q : players) topUpCheat(q);
        pruneRetired();
        version++;
    }

    /** Paying toward a land found by an event (free during its event) or toward a colony (free during a turn). */
    private void colonize(Player p, Map<String, Object> a) {
        LandPayment lp = landPayment(p, a, Res.empty());
        Frontier f = lp.land();
        if (!f.fromEvent) {
            // an opened face-up land (a colony): anyone, on their turn, free
            if (!f.opened) throw new GameException("Play a Settle card on the " + f.land.def.name + " first to open it for settling.");
            myTurn(p);
            payLand(p, lp);
            version++;
            return;
        }
        if (phase != Phase.EVENTS || pending == null || pending.event.id != f.eventCard) throw new GameException("Too late for that land.");
        if (Boolean.TRUE.equals(pending.ready.get(p.seat))) throw new GameException("You have already passed on this event.");
        payLand(p, lp);
    }

    private void myTurn(Player p) {
        if (phase != Phase.TURNS) throw new GameException("Wait for the events to be resolved.");
        if (p.done) throw new GameException("You are done for this round.");
    }

    private void move(Player p, Map<String, Object> a) {
        Object from = a.get("from"), to = a.get("to");
        boolean fromIdle = "idle".equals(String.valueOf(from)), toIdle = "idle".equals(String.valueOf(to));
        if (String.valueOf(from).equals(String.valueOf(to))) throw new GameException("Pick a different place to move the worker to.");
        Building fb = fromIdle ? null : p.building(Y.toInt(from));
        Building tb = toIdle ? null : p.building(Y.toInt(to));
        if (fromIdle ? p.idle == 0 : fb.workers == 0) throw new GameException("There is no worker there.");
        if (tb != null && tb.workers >= activeSlots(p, tb)) throw new GameException(tb.def.name + " has no free worker slot.");
        if (fromIdle) p.idle--; else fb.workers--;
        if (toIdle) p.idle++; else tb.workers++;
        log(p.name + " moves a worker " + (fromIdle ? "" : "from the " + fb.def.name + " ") + "to "
                + (toIdle ? "rest (idle)" : "the " + tb.def.name) + ".");
    }

    /** Base cost, +{@code buildingEscalation} production per level the building already has, minus discounts. */
    public EnumMap<Res, Integer> buildCost(Player p, BuildingDef b) {
        Mods m = mods(p);
        Building existing = p.ofType(b.id);
        int levels = existing == null ? 0 : existing.level();
        EnumMap<Res, Integer> cost = Res.empty();
        EnumMap<Res, Integer> fixed = m.fixedCost.get(b.id);
        if (fixed != null) {
            fixed.forEach((r, v) -> cost.put(r, v));       // a leader makes it cost only this
            return cost;
        }
        b.cost.forEach((r, v) -> {
            int c = v + (r == Res.PRODUCTION ? levels * content.rules.buildingEscalation : 0);
            int off = m.buildDiscount.get(r) + (m.buildingDiscount.containsKey(b.id) ? m.buildingDiscount.get(b.id).get(r) : 0);
            cost.put(r, Math.max(c > 0 && off > 0 ? 1 : 0, c - (c > 0 ? off : 0)));
        });
        return cost;
    }

    /** Worker slots a player may have in a building type: home slots plus what the realm's territories add. */
    public int capacity(Player p, String type) {
        BuildingDef def = content.buildings.get(type);
        String key = def == null ? type : def.slotKey;
        Integer home = content.rules.homeSlots.get(key);
        if (home == null) return Integer.MAX_VALUE;
        int cap = home + mods(p).maxSlots.getOrDefault(key, 0);
        for (Territory t : realm) cap += t.def.slots.getOrDefault(key, 0);
        return cap;
    }

    /** Slots that work: a building above what the land allows is inactive until there is room for it again. */
    public int activeSlots(Player p, Building b) {
        return Math.min(b.slots, capacity(p, b.def.id));
    }

    /** Workers that produce (those in inactive slots don't). */
    public int working(Player p, Building b) {
        return Math.min(b.workers, activeSlots(p, b));
    }

    public int freeSlots(Player p) {
        int n = 0;
        for (Building b : p.buildings) n += Math.max(0, activeSlots(p, b) - b.workers);
        return n;
    }

    /** Base food (6 until Agriculture takes 3 off), +{@code growthPerPerson} for every person beyond the first. */
    public EnumMap<Res, Integer> growthCost(Player p) {
        EnumMap<Res, Integer> c = new EnumMap<>(content.rules.growthCost);
        int extra = Math.max(0, p.population() - 1) * content.rules.growthPerPerson;
        c.merge(Res.FOOD, extra - mods(p).growthDiscount, Integer::sum);
        c.put(Res.FOOD, Math.max(0, c.get(Res.FOOD)));
        return c;
    }

    public int colonizationValue() {
        int v = 0;
        for (Territory t : realm) v += t.def.colonization;
        return v;
    }

    /** Whether {@code p} may build the building now: as for everyone, or once at level 1 through a minor wonder (The First Mine gives the Mine, The First Farms the Farm). */
    public boolean canBuild(Player p, BuildingDef b) {
        if (canBuild(b)) return true;
        return b.buildable && b.locked && !civMods().retired.contains(b.id) && mods(p).unlockedOnce.contains(b.id) && p.ofType(b.id) == null;
    }

    /** Whether a building may be built now: locked ones (the market) wait for the tech that unlocks them. */
    public boolean canBuild(BuildingDef b) {
        return b.buildable && (!b.locked || civMods().unlocked.contains(b.id)) && !civMods().retired.contains(b.id);
    }

    /**
     * Why {@code p} can't build or expand this building as things stand (the land, the technologies), or null if they can.
     * Whether it is their turn and whether they can pay are not part of this: the caller checks those.
     */
    public String whyNotBuild(Player p, BuildingDef b) {
        if (!b.buildable) return "This can't be built or expanded.";
        if (!canBuild(p, b)) {
            if (b.locked && !canBuild(b) && mods(p).unlockedOnce.contains(b.id) && p.ofType(b.id) != null)
                return "Your minor wonder gave you one " + b.name + " but no more: a technology must unlock it first to expand it.";
            return civMods().retired.contains(b.id) ? "No more " + b.name.toLowerCase() + "s can be built: a technology has made them obsolete." : "The " + b.name + " isn't available yet: a technology must unlock it first.";
        }
        Building existing = p.ofType(b.id);
        int cap = capacity(p, b.id);
        if ((existing == null ? 0 : existing.slots) >= cap)
            return "Your land has room for only " + cap + " " + b.name.toLowerCase() + " worker slots. Settle more territory.";
        return null;
    }

    private void build(Player p, Map<String, Object> a) {
        String id = Y.s(a, "building", "");
        BuildingDef b = content.buildings.get(id);
        if (b == null || !b.buildable) throw new GameException("You can't build that.");
        String why = whyNotBuild(p, b);
        if (why != null) throw new GameException(why);
        pay(p, buildCost(p, b));
        Building built = addBuilding(p, b);
        // idle people move into the new slots at once (no action)
        int moved = Math.min(p.idle, built.slots - built.workers);
        built.workers += moved;
        p.idle -= moved;
        log(built.level() == 1 ? p.name + " builds a " + b.name + "."
                : p.name + " expands the " + b.name + " to level " + built.level() + " (" + built.slots + " worker slots).");
        if (moved > 0) log(moved + " idle " + (moved == 1 ? "person starts" : "people start") + " working there.");
    }

    private void pick(Player p, Map<String, Object> a) {
        int i = Y.i(a, "slot", -1);
        if (i < 0 || i >= queue.size()) throw new GameException("No card in that queue slot.");
        Slot s = queue.get(i);
        if (!picksLocked && pickSeconds > 0 && pickLeftMillis() <= 0) {
            picksLocked = true;
            log("The time to pick cards is over: the queue is closed until the next round.");
        }
        if (picksLocked) throw new GameException("The time to pick cards is over for this round.");
        if (s.taken) throw new GameException("That card was just taken.");
        if (s.card.def.type == CardType.ERA_END) throw new GameException("An end-of-era card can't be taken: it only counts down the era.");
        s.taken = true;
        if (!s.card.def.isEvent()) {
            log(p.name + " takes " + s.card.def.name + " from the queue.");
            take(p, s.card);
            return;
        }
        intoFutureDeck(s.card);
        log(p.name + " takes on the event " + s.card.def.name + " (to the future deck) and gets the face-down card.");
        CardInst under = s.under;
        while (under != null && under.def.isEvent()) {
            intoFutureDeck(under);
            log("The face-down card was another event; it goes face down into the future deck.");
            under = nextCard();
        }
        if (under != null) take(p, under);
        p.faceDown = under;                               // shown to the player whatever it was: a city state or a great wonder never reaches the hand
        p.faceDownSeq++;
    }

    private void installLeader(Player p, CardDef d) {
        if (p.leader != null) log(p.leader.name + " steps down.");
        p.leader = d;
        p.pendingLeader = null;
        p.freeTechUsed = false;
        log(p.name + " has the great person " + d.name + ": " + d.text);
    }

    /** Drops one of the player's bonuses (a minor wonder) for good: the card goes with it. */
    private void removeBonus(Player p, Map<String, Object> a) {
        String id = Y.s(a, "card", "");
        CardDef d = p.minorWonders.stream().filter(x -> x.id.equals(id)).findFirst()
                .orElseThrow(() -> new GameException("You have no such bonus."));
        p.minorWonders.remove(d);
        trades.removeIf(t -> t.def == d && t.owner == p.seat);
        for (Building b : p.buildings) b.upgrades.remove(d);
        p.warriorUpgrades.remove(d);
        p.populationUpgrades.remove(d);
        log(p.name + " gives up " + d.name + ".");
    }

    private void chooseLeader(Player p, Map<String, Object> a) {
        if (p.pendingLeader == null) throw new GameException("You have no new great person to decide on.");
        if (Y.b(a, "replace")) installLeader(p, p.pendingLeader);
        else {
            log(p.name + " keeps " + p.leader.name + " and turns " + p.pendingLeader.name + " away.");
            p.pendingLeader = null;
        }
    }

    /** A card a player gets: into their hand, except great wonders, which go on the board for the whole team to build. */
    private void take(Player p, CardInst c) {
        if (c.def.type == CardType.CITY_STATE) {
            TerritoryDef def = content.territories.get(c.def.land);
            Frontier f = new Frontier(new Territory(nextId++, def), false, -1);
            f.opened = true;                              // open for the whole tribe to pay toward
            frontier.add(f);
            log(p.name + " finds the city state " + def.name + ": it waits among the unsettled territories (" + def.text + ").");
            return;
        }
        if (c.def.type != CardType.GREAT_WONDER) {
            p.hand.add(c);
            return;
        }
        WonderDef w = content.greatWonders.get(c.def.wonder);
        boolean known = builtWonders.contains(w) || greatWonders.stream().anyMatch(x -> x.def == w);
        if (known) return;
        WonderProgress added = new WonderProgress(w);
        added.owner = p.seat;
        greatWonders.add(added);
        log(p.name + " brings the great wonder " + w.name + " to the tribe: everyone can now help build it.");

    }

    private CardInst handCard(Player p, Map<String, Object> a) {
        int id = Y.i(a, "card", -1);
        for (CardInst c : p.hand) if (c.id == id) return c;
        throw new GameException("That card isn't in your hand.");
    }

    /** What a great person costs, in any mix of resources. */
    public static final int LEADER_COST_PER_ERA = 4;

    /** 4 for each era counted from the first: 4 in the Prehistoric era, 8 in the Ancient. */
    public int leaderCost() {
        return LEADER_COST_PER_ERA * (eraIndex + 1);
    }

    /** Plays a great person from the hand: it costs {@link #leaderCost()} of any resources and replaces the current one. */
    private void playLeader(Player p, CardInst c, Map<String, Object> a) {
        EnumMap<Res, Integer> give = Res.parse(a.get("resources"));
        if (give.values().stream().anyMatch(v -> v < 0)) throw new GameException("Amounts can't be negative.");
        int sum = give.values().stream().mapToInt(Integer::intValue).sum();
        if (sum == 0) {                                   // nothing chosen: take from what the player has most of
            for (int i = 0; i < leaderCost(); i++) {
                Res top = null;
                for (Res r : Res.values()) if (p.res.get(r) - give.get(r) > 0 && (top == null || p.res.get(r) - give.get(r) > p.res.get(top) - give.get(top))) top = r;
                if (top == null) throw new GameException("A great person costs " + leaderCost() + " resources, of any kind.");
                give.merge(top, 1, Integer::sum);
            }
        } else if (sum != leaderCost()) throw new GameException("A great person costs exactly " + leaderCost() + " resources, of any kind.");
        for (Res r : Res.values()) if (p.res.get(r) < give.get(r)) throw new GameException("Not enough " + r.key() + ".");
        pay(p, give);
        p.hand.remove(c);
        log(p.name + " pays " + Res.describe(give) + " for " + c.def.name + ".");
        installLeader(p, c.def);
    }

    private void play(Player p, Map<String, Object> a) {
        CardInst c = handCard(p, a);
        CardDef d = c.def;
        if (d.type == CardType.RESPONSE) throw new GameException(d.name + " can only be played when an event resolves.");
        if (d.type == CardType.GREAT_WONDER) throw new GameException("Great wonders are built on the board.");
        if (d.type == CardType.LEADER) {
            playLeader(p, c, a);
            return;
        }
        if (p.owns(d)) throw new GameException("You already have " + d.name + ".");
        if (d.type == CardType.TECH) {
            for (Player o : players) if (o.techs.contains(d)) throw new GameException(o.name + " has already researched " + d.name + ": it helps everyone.");
        }
        boolean settles = d.effects.stream().anyMatch(e -> e.containsKey("settle"));
        boolean cores = d.effects.stream().anyMatch(e -> e.containsKey("core"));
        Map<String, Object> tradeEffect = d.effects.stream().filter(e -> e.containsKey("trade") || e.containsKey("steal")).findFirst().orElse(null);
        Frontier land = null;
        Territory core = null;
        boolean trading = d.type == CardType.TRADING || d.tradeSlot;
        int tradeOpt = 0, tradeHost = p.seat;
        if (trading) {
            // a trading card offers choices (what the route does), and goes into a player's trade slot: yours, or a teammate's
            if (tradeEffect != null) {
                List<?> options = (List<?>) (tradeEffect.containsKey("trade") ? tradeEffect.get("trade") : tradeEffect.get("steal"));
                tradeOpt = Y.i(a, "option", 0);
                if (tradeOpt < 0 || tradeOpt >= options.size()) throw new GameException("Choose which trade you want.");
            }
            boolean steals = d.effects.stream().anyMatch(e -> e.containsKey("steal"));
            int dflt = p.seat;
            if (steals) for (Player o : players) if (o.seat != p.seat && hosted(o.seat) == null) { dflt = o.seat; break; }
            tradeHost = Y.i(a, "host", dflt);
            if (tradeHost >= players.size()) throw new GameException("Pick a player.");
            if (steals && tradeHost == p.seat) throw new GameException(d.name + " is placed on another player.");
        }
        LandPayment opening = null;
        if (settles) {
            opening = landPayment(p, a, d.cost, true);
            land = opening.land();
            if (land.fromEvent) throw new GameException("Lands found by events are settled during their event, without a card.");
            if (land.opened) throw new GameException("The " + land.land.def.name + " is already open for settling.");
        }
        if (cores) core = ownTerritory(a);
        Object strikeEffect = d.effects.stream().filter(e -> e.containsKey("preemptiveStrike")).map(e -> e.get("preemptiveStrike")).findFirst().orElse(null);
        int strikeTroops = 0, strikeKills = 0;
        if (strikeEffect != null) {
            int per = Y.toInt(strikeEffect);
            strikeTroops = Y.i(a, "troops", 0);
            if (threat <= 0) throw new GameException("No enemies are massing: there is no one to strike.");
            if (strikeTroops < 1) throw new GameException("Send at least 1 troop.");
            if (strikeTroops > p.army - p.committed) throw new GameException("You have " + (p.army - p.committed) + " free troops.");
            strikeTroops = Math.min(strikeTroops, (threat + per - 1) / per);      // no more than it takes to clear them all
            strikeKills = Math.min(threat, strikeTroops * per);
        }
        if (d.type == CardType.TECH && freeTechAvailable(p)) {
            p.freeTechUsed = true;
            log(p.leader.name + ": " + d.name + " is researched for free.");
        } else {
            pay(p, d.cost);
        }
        p.hand.remove(c);
        if (d.type == CardType.TECH) {
            p.techs.add(d);
            sciencePoints++;
            log("Science: +1 point for " + d.name + ".");
        }
        if (d.type == CardType.MINOR_WONDER) p.minorWonders.add(d);
        log(p.name + " plays " + d.name + ".");
        if (a.get("building") != null) {
            int bid = Y.toInt(a.get("building"));
            popInto = p.buildings.stream().filter(b -> b.id == bid).findFirst().orElse(null);
            popFor = p;
        }
        gainChoice = Y.s(a, "choice", null);
        try {
            applyImmediate(d.type == CardType.ACTION ? scaledByEra(d.effects) : d.effects, List.of(p), p, 1.0, false);
        } finally {
            popInto = null;
            popFor = null;
            gainChoice = null;
        }
        if (strikeTroops > 0) {
            p.army -= strikeTroops;
            threat -= strikeKills;
            log(p.name + " sends " + strikeTroops + " troops against the massing enemies: " + strikeKills + " are killed (" + threat + " still massing). The troops are lost.");
        }
        if (land != null) {
            land.opened = true;
            log("The " + land.land.def.name + " becomes a colony: anyone can now send resources, troops and settlers to it (free on their turn).");
            refillLands();
            LandPayment now = landPayment(p, a, Res.empty(), true);
            if (!Res.isZero(now.res()) || now.troops() > 0 || now.settlers() > 0) payLand(p, now);
        }
        if (trading) {
            Trade t = new Trade(++tradeSeq, p.seat, d, tradeOpt);
            trades.add(t);
            placeTrade(t, tradeHost);
        }
        if (core != null) {
            core.cored = true;
            log("The " + core.def.name + " becomes a core territory.");
        }
    }

    private String gainChoice;
    private int alertSeq;

    /** Puts a trade card into a player's trade slot (host -1 or a taken slot: the owner's unused pile instead). */
    private void placeTrade(Trade t, int host) {
        Player owner = players.get(t.owner);
        if (host < 0) {
            t.host = -1;
            log(owner.name + " keeps " + t.def.name + " in their unused cards.");
            return;
        }
        Player h = players.get(host);
        if (hosted(host) != null) {
            t.host = -1;
            log(h.name + "'s trade slot is taken, so " + t.def.name + " goes to " + owner.name + "'s unused cards.");
            return;
        }
        t.host = host;
        log(owner.name + " puts " + t.def.name + " in " + (h == owner ? "their own" : h.name + "'s") + " trade slot.");
        for (Map<String, Object> e : t.def.effects) if (e.containsKey("steal")) {
            Map<String, Object> o = Y.map(((List<?>) e.get("steal")).get(t.option));
            String what = Res.parse(o.get("lose")).entrySet().stream().filter(x -> x.getValue() > 0).map(x -> x.getKey().key()).findFirst().orElse("resources");
            alerts.add(new Alert(++alertSeq, host, "Betrayal! someone is stealing your " + what + "."));
            while (alerts.size() > 30) alerts.remove(0);
        }
    }

    private Trade tradeOf(Map<String, Object> a) {
        int id = Y.i(a, "trade", -1);
        return trades.stream().filter(t -> t.id == id).findFirst().orElseThrow(() -> new GameException("No such trading card."));
    }

    /** Free: moves one of your unused trading cards into a player's empty trade slot. */
    private void place(Player p, Map<String, Object> a) {
        Trade t = tradeOf(a);
        if (t.owner != p.seat) throw new GameException("That card isn't yours.");
        if (t.host >= 0) throw new GameException(t.def.name + " is already in a trade slot.");
        int host = Y.i(a, "host", -1);
        if (host < 0 || host >= players.size()) throw new GameException("Pick a player.");
        if (hosted(host) != null) throw new GameException(players.get(host).name + "'s trade slot is taken. Remove its card first.");
        if (t.def.effects.stream().anyMatch(e -> e.containsKey("steal")) && host == p.seat) throw new GameException(t.def.name + " is placed on another player.");
        placeTrade(t, host);
    }

    /** One action: puts one of your unused trading cards into an occupied trade slot; the card that was there goes back to its owner's unused cards. */
    private void replace(Player p, Map<String, Object> a) {
        Trade t = tradeOf(a);
        if (t.owner != p.seat) throw new GameException("That card isn't yours.");
        if (t.host >= 0) throw new GameException(t.def.name + " is already in a trade slot.");
        int host = Y.i(a, "host", -1);
        if (host < 0 || host >= players.size()) throw new GameException("Pick a player.");
        Trade old = hosted(host);
        if (old == null) throw new GameException("That trade slot is empty: place the card for free instead.");
        if (t.def.effects.stream().anyMatch(e -> e.containsKey("steal")) && host == p.seat) throw new GameException(t.def.name + " is placed on another player.");
        old.host = -1;
        log(p.name + " replaces " + old.def.name + " with " + t.def.name + " in " + players.get(host).name + "'s trade slot: " + old.def.name + " goes to " + players.get(old.owner).name + "'s unused cards.");
        placeTrade(t, host);
    }

    /** One action: takes a trading card out of its slot (by its owner, or by the player it sits on); it goes to its owner's unused cards. */
    private void unplace(Player p, Map<String, Object> a) {
        Trade t = tradeOf(a);
        if (t.host < 0) throw new GameException(t.def.name + " is not in a trade slot.");
        if (t.owner != p.seat && t.host != p.seat) throw new GameException("Only its owner, or the player it sits on, can remove it.");
        t.host = -1;
        log(p.name + " removes " + t.def.name + " from the trade slot: it goes to " + players.get(t.owner).name + "'s unused cards.");
    }

    private void grow(Player p, Map<String, Object> a) {
        // the new person may be put in a chosen building with a free slot (else the first free one, or idle)
        Building into = null;
        if (a.get("building") != null) {
            int id = Y.toInt(a.get("building"));
            into = p.buildings.stream().filter(b -> b.id == id).findFirst().orElseThrow(() -> new GameException("You have no such building."));
            if (into.workers >= activeSlots(p, into)) throw new GameException("The " + into.def.name + " has no free slot.");
        }
        pay(p, growthCost(p));
        if (into != null) into.workers++; else addPopulation(p, 1);
        log(p.name + " grows by 1 Population" + (into != null ? ", who goes to the " + into.def.name : "") + ".");
    }

    /** True if the player's great person (Archimedes) lets their next technology be played free. */
    public boolean freeTechAvailable(Player p) {
        return p.leader != null && !p.freeTechUsed && p.leader.effects.stream().anyMatch(e -> e.containsKey("freeTech"));
    }

    /** What training a troop costs: the rule's price, plus Spear Men's extra. */
    public EnumMap<Res, Integer> recruitCost(Player p) {
        EnumMap<Res, Integer> c = new EnumMap<>(content.rules.recruitCost);
        mods(p).recruitExtra.forEach((r, v) -> c.merge(r, v, Integer::sum));
        return c;
    }

    /** Food the troops eat each round (Spear Men): half a food per troop, rounded up. */
    /** What a player's buildings cost to keep every round (the Market: 1 food and 1 production). */
    public EnumMap<Res, Integer> buildingUpkeep(Player p) {
        EnumMap<Res, Integer> total = Res.empty();
        Mods m = mods(p);
        for (Building b : p.buildings) {
            b.def.upkeep.forEach((r, v) -> total.merge(r, v, Integer::sum));
            var extra = m.buildingUpkeep.get(b.def.id);
            if (extra != null) extra.forEach((r, v) -> total.merge(r, v * working(p, b), Integer::sum));   // per working person
        }
        return total;
    }

    /** How many eras ago the wonder's era was (0 for this era). */
    private int eraAge(String era) {
        for (int i = 0; i < content.eras.size(); i++) if (content.eras.get(i).id.equals(era)) return Math.max(0, eraIndex - i);
        return 0;
    }

    /** Production a player pays each round for wonders (great and minor) of earlier eras: 1 per era they are removed from. */
    public int wonderUpkeep(Player p) {
        int total = 0;
        for (WonderDef w : builtWonders) if (!obsolete(w)) total += eraAge(w.era);
        if (mods(p).halveWonderUpkeep) total = (total + 1) / 2;
        return total;
    }

    public int troopUpkeep(Player p) {
        return (int) Math.ceil(p.army * mods(p).troopUpkeep - 1e-9);
    }

    /** Health as the world sees it: the stat, less what unhealthy lands (jungle, deltas) take off while held. */
    public int effectiveHealth() {
        return Math.max(0, health + civMods().healthMod);
    }

    private void recruit(Player p) {
        pay(p, recruitCost(p));
        p.army++;
        boolean free = !p.freeRecruitUsed && mods(p).freeRecruit > 0;
        if (free) p.freeRecruitUsed = true;
        log(p.name + " trains 1 troop (army " + p.army + ")" + (free ? ", which takes no action (" + p.leader.name + ")." : "."));
    }

    private void contribute(Player p, Map<String, Object> a) {
        String id = Y.s(a, "wonder", "");
        WonderProgress w = greatWonders.stream().filter(x -> x.def.id.equals(id) && !x.done).findFirst()
                .orElseThrow(() -> new GameException("That great wonder can't be built now."));
        EnumMap<Res, Integer> give = Res.parse(a.get("resources"));
        EnumMap<Res, Integer> cost = w.def.cost(players.size());
        boolean fromPool = Y.b(a, "fromPool");
        int factor = 1 + mods(p).wonderDouble;                 // Ġgantija Temples: what is given counts double
        EnumMap<Res, Integer> credit = Res.empty();
        for (Res r : Res.values()) {
            int left = cost.get(r) - w.paid.get(r);
            if (give.get(r) < 0) throw new GameException("Amounts can't be negative.");
            if (give.get(r) * factor > left) give.put(r, (left + factor - 1) / factor);
            credit.put(r, Math.min(left, give.get(r) * factor));
        }
        if (Res.isZero(give)) {
            EnumMap<Res, Integer> still = Res.empty();
            for (Res r : Res.values()) still.put(r, cost.get(r) - w.paid.get(r));
            throw new GameException(w.def.name + " still needs " + Res.describe(still) + ". Enter an amount of one of those.");
        }
        if (fromPool) payFromPool(give); else pay(p, give);
        credit.forEach((r, v) -> w.paid.merge(r, v, Integer::sum));
        EnumMap<Res, Integer> mine = w.bySeat.computeIfAbsent(p.seat, x -> Res.empty());
        credit.forEach((r, v) -> mine.merge(r, v, Integer::sum));
        log(p.name + " gives " + Res.describe(give) + (fromPool ? " from the shared pool" : "") + " to " + w.def.name
                + (factor > 1 ? " (counts double: " + Res.describe(credit) + ")" : "") + ".");
        if (w.paid.equals(cost)) completeWonder(w, p, Y.i(a, "territory", -1));
    }

    /** Admin cheat: finish a great wonder at once, paid in full, standing in the given territory. */
    public void cheatCompleteWonder(int seat, String id, int tid) {
        WonderProgress w = greatWonders.stream().filter(x -> x.def.id.equals(id) && !x.done).findFirst()
                .orElseThrow(() -> new GameException("That great wonder can't be built now."));
        Player p = players.get(seat);
        EnumMap<Res, Integer> cost = w.def.cost(players.size());
        cost.forEach((r, v) -> w.paid.put(r, v));
        log(p.name + " (admin) completes " + w.def.name + " with a cheat.");
        completeWonder(w, p, tid);
    }

    private void completeWonder(WonderProgress w, Player p, int tid) {
        w.done = true;
        builtWonders.add(w.def);
        Territory where = null;
        for (Territory t : realm) if (t.id == tid) where = t;
        if (where == null) where = realm.stream().min((x, y) -> x.wonders.size() - y.wonders.size()).orElseThrow();
        where.wonders.add(w.def);
        log("The great wonder " + w.def.name + " is complete, in the " + where.def.name + "! " + w.def.text);
        applyImmediate(w.def.effects, players, p, 1.0, false);
        for (Map<String, Object> e : w.def.effects) {
            if (!e.containsKey("coreTerritory")) continue;
            for (int i = 0; i < Y.toInt(e.get("coreTerritory")); i++) {
                Territory t = !where.cored ? where : realm.stream().filter(x -> !x.cored).findFirst().orElse(null);
                if (t == null) break;
                t.cored = true;
                log("The " + t.def.name + " becomes a core territory.");
            }
        }
        refillLands();
    }

    private void cleanse(Player p, Map<String, Object> a) {
        int id = Y.i(a, "event", -1);
        CardInst e = persistentEvents.stream().filter(x -> x.id == id).findFirst()
                .orElseThrow(() -> new GameException("No such lasting event."));
        pay(p, e.def.cleanseCost);
        persistentEvents.remove(e);
        pastEvents.add(e);
        log(p.name + " lifts " + e.def.name + ".");
    }

    /** Keeps {@code faceUpLands} face-up lands (the ones not from events). */
    private void refillLands() {
        int want = content.rules.faceUpLands + civMods().faceUpLands;
        // colonies (lands opened with a Settle card) no longer count as face-up lands
        while (frontier.stream().filter(f -> !f.fromEvent && !f.opened).count() < want && !worldDeck.isEmpty()) {
            frontier.add(new Frontier(worldDeck.remove(0), false, -1));
        }
    }

    /** The full resource cost of a land now: per player, rising with the realm, lowered by colonization value. */
    public EnumMap<Res, Integer> settleCost(Frontier f) {
        int n = players.size();
        TerritoryDef def = f.land.def;
        EnumMap<Res, Integer> cost = Res.empty();
        if (def.special) {
            def.costPerPlayer.forEach((r, v) -> cost.put(r, v * n));
            return discounted(cost);
        }
        Content.Rules r = content.rules;
        int extra = Math.max(0, realm.size() - r.colonizeFreeTerritories);
        int discount = colonizationValue();
        for (Res x : Res.values()) cost.put(x, r.colonizeCostPerPlayer.get(x) + extra * r.colonizeEscalationPerPlayer.get(x));
        for (Res x : List.of(Res.PRODUCTION, Res.FOOD)) {
            int c = Math.min(discount, cost.get(x));
            cost.put(x, cost.get(x) - c);
            discount -= c;
        }
        cost.replaceAll((x, v) -> v * n);
        return discounted(cost);
    }

    /** Lasting discounts on settling (e.g. the Great Lighthouse), off the land's whole cost. */
    private EnumMap<Res, Integer> discounted(EnumMap<Res, Integer> cost) {
        civMods().settleDiscount.forEach((r, v) -> cost.put(r, Math.max(0, cost.get(r) - v)));
        return cost;
    }

    /** Troops needed: the land's enemy strength plus a special land's own troop cost. Troops sent are spent. */
    public int settleTroops(Frontier f) {
        int enemy = f.enemy;
        if (leaderWith("noEnemy") != null) enemy = 0;                      // Alexander the Great
        else if (leaderWith("halveEnemy") != null) enemy = (enemy + 1) / 2;   // The First Conqueror
        return enemy + f.land.def.armyPerPlayer * players.size();
    }

    /** Settlers needed: per player (special lands their own number, other lands the rule's), minus free settlers. */
    public int settleSettlers(Frontier f) {
        int per = f.land.def.special ? f.land.def.populationPerPlayer : content.rules.colonizeSettlersPerPlayer;
        return Math.max(0, per * players.size() + civMods().settlerCost - civMods().freeSettlers);
    }

    /** The whole tribe's strength against an invasion: every player's fighting strength plus what the technologies add. */
    public int tribeStrength() {
        return players.stream().mapToInt(x -> fighting(x, x.army)).sum() + civMods().invasionDefense;
    }

    /** The worst an invasion of this kind could bring now: its own strength plus the strongest enemy cards that could be massed to it. */
    public int worstInvasionStrength(CardDef invasion) {
        List<Integer> deck = new ArrayList<>(enemyDeck);
        deck.sort(java.util.Comparator.reverseOrder());
        int massed = deck.stream().limit(Math.max(0, threat)).mapToInt(Integer::intValue).sum();
        return invasion.strength(players.size(), realm.size()) + massed + civMods().invasionStrength;
    }

    /** What an invasion that a False Flag-like card would bring (null if the card brings none). */
    public CardDef invasionOf(CardDef card) {
        for (Map<String, Object> e : card.effects) if (e.get("invasion") != null) return content.cards.get(e.get("invasion").toString());
        return null;
    }

    /** Military strength of a number of troops: Bronze Working adds 1 for every 2. */
    public int strength(int troops) {
        Mods m = civMods();
        return troops + (troops / 2) * m.strengthPerTwoTroops;
    }

    /** A player's strength for settling lands: Bronze Working's bonus plus a leader like Julius Caesar's. */
    public int strength(Player p, int troops) {
        return strength(troops) + (troops / 2) * mods(p).ownStrengthPerTwoTroops + troops * mods(p).troopStrength;
    }

    /** A player's strength in a raid or invasion: the above plus a leader's flat bonus (Gilgamesh). */
    public int fighting(Player p, int troops) {
        return strength(p, troops) + mods(p).strengthBonus;
    }

    /** The fewest troops whose strength reaches {@code needed}. */
    private int troopsFor(Player p, int needed) {
        int t = 0;
        while (strength(p, t) < needed) t++;
        return t;
    }

    /** What is still missing. */
    public EnumMap<Res, Integer> settleLeft(Frontier f) {
        EnumMap<Res, Integer> left = settleCost(f);
        left.replaceAll((r, v) -> Math.max(0, v - f.paid.get(r)));
        return left;
    }

    private record LandPayment(Frontier land, EnumMap<Res, Integer> res, int troops, int settlers) {}

    /**
     * Checks a payment toward a land (amounts capped at what is missing) without changing anything. {@code reserved}
     * is what the player also has to pay for the card itself.
     */
    private LandPayment landPayment(Player p, Map<String, Object> a, Map<Res, Integer> reserved) {
        return landPayment(p, a, reserved, false);
    }

    private LandPayment landPayment(Player p, Map<String, Object> a, Map<Res, Integer> reserved, boolean allowEmpty) {
        int id = Y.i(a, "land", -1);
        Frontier f = frontier.stream().filter(x -> x.land.id == id).findFirst()
                .orElseThrow(() -> new GameException("Choose a land to settle."));
        EnumMap<Res, Integer> give = Res.parse(a.get("resources"));
        int troops = Y.i(a, "army", 0), settlers = Y.i(a, "population", 0);
        if (troops < 0 || settlers < 0 || give.values().stream().anyMatch(v -> v < 0)) throw new GameException("Amounts can't be negative.");
        EnumMap<Res, Integer> left = settleLeft(f);
        give.replaceAll((r, v) -> Math.min(v, left.get(r)));
        troops = Math.min(troops, troopsFor(p, Math.max(0, settleTroops(f) - f.troopsPaid)));
        settlers = Math.min(settlers, Math.max(0, settleSettlers(f) - f.settlersPaid));
        for (Res r : Res.values()) {
            if (p.res.get(r) < give.get(r) + reserved.getOrDefault(r, 0)) throw new GameException("Not enough " + r.key() + ".");
        }
        if (troops > p.army - p.committed) throw new GameException("You have " + (p.army - p.committed) + " free troops.");
        if (settlers > p.population() - 1) throw new GameException("You must keep at least one person at home: you can send " + Math.max(0, p.population() - 1) + " settlers.");
        boolean done = Res.isZero(settleLeft(f)) && f.troopsPaid >= settleTroops(f) && f.settlersPaid >= settleSettlers(f);
        if (!allowEmpty && !done && Res.isZero(give) && troops == 0 && settlers == 0) throw new GameException("Send something the " + f.land.def.name + " still needs.");
        return new LandPayment(f, give, troops, settlers);
    }

    private void payLand(Player p, LandPayment lp) {
        Frontier f = lp.land();
        pay(p, lp.res());
        lp.res().forEach((r, v) -> f.paid.merge(r, v, Integer::sum));
        EnumMap<Res, Integer> mine = f.bySeat.computeIfAbsent(p.seat, x -> Res.empty());
        lp.res().forEach((r, v) -> mine.merge(r, v, Integer::sum));
        // troops sent count fully against the land's enemy strength, and all of them are lost in the fighting
        int troopsLost = lp.troops();
        p.army -= troopsLost;
        f.troopsPaid += strength(p, lp.troops());
        f.settlersPaid += lp.settlers();
        String what = Res.describe(lp.res()) + (lp.troops() > 0 ? ", " + lp.troops() + " troops (" + troopsLost + " lost)" : "") + (lp.settlers() > 0 ? ", " + lp.settlers() + " settlers" : "");
        log(p.name + " sends " + what + " toward the " + f.land.def.name + ".");
        if (lp.settlers() > 0) losePopulation(p, lp.settlers());
        if (Res.isZero(settleLeft(f)) && f.troopsPaid >= settleTroops(f) && f.settlersPaid >= settleSettlers(f)) {
            frontier.remove(f);
            realm.add(f.land);
            log("The " + f.land.def.name + " is settled and joins the realm! " + f.land.def.text);
            if (f.land.pendingWonder != null) {
                WonderDef w = f.land.pendingWonder;
                f.land.pendingWonder = null;
                completeWonder(new WonderProgress(w), p, f.land.id);       // the wonder on the land is built at once
            }
            refillLands();
        }
    }

    /** Found lands that weren't settled in time are gone; nothing paid comes back. */
    private void loseFoundLands(int eventCard) {
        for (Frontier f : List.copyOf(frontier)) {
            if (!f.fromEvent || f.eventCard != eventCard) continue;
            frontier.remove(f);
            log("The " + f.land.def.name + " was not settled in time and is lost to the realm" + (Res.isZero(f.paid) && f.troopsPaid == 0 ? "." : "; what was sent is gone."));
        }
    }

    private Territory ownTerritory(Map<String, Object> a) {
        int id = Y.i(a, "territory", -1);
        Territory t = realm.stream().filter(x -> x.id == id).findFirst()
                .orElseThrow(() -> new GameException("Choose a territory of the realm."));
        if (t.cored) throw new GameException("The " + t.def.name + " is already a core territory.");
        return t;
    }

    /** An event (or Send Scouts) finds a land: it must be settled at once. */
    /** A great wonder of this era that is not in the game yet: not built, not being built, not in the deck or the queue. */
    private WonderDef unusedWonder() {
        List<WonderDef> free = new ArrayList<>();
        for (WonderDef w : content.greatWonders.values()) {
            if (!era().id.equals(w.era) || builtWonders.contains(w)) continue;
            if (greatWonders.stream().anyMatch(x -> x.def == w)) continue;
            if (frontier.stream().anyMatch(f -> f.land.pendingWonder == w)) continue;
            boolean inDeck = eraDeck.stream().anyMatch(c -> w.id.equals(c.def.wonder))
                    || queue.stream().anyMatch(sl -> w.id.equals(sl.card.def.wonder) || (sl.under != null && w.id.equals(sl.under.def.wonder)))
                    || players.stream().anyMatch(p -> p.turnDraw != null && w.id.equals(p.turnDraw.def.wonder));
            if (!inDeck) free.add(w);
        }
        return free.isEmpty() ? null : free.get(rng.nextInt(free.size()));
    }

    private void discover(TerritoryDef def) {
        Territory land;
        if (def.special) {
            land = new Territory(nextId++, def);
            if (def.hasWonder) land.pendingWonder = unusedWonder();
        } else {
            land = worldDeck.stream().filter(t -> t.def == def).findFirst().orElse(null);
            if (land == null) return;
            worldDeck.remove(land);
        }
        if (phase == Phase.EVENTS && pending != null) {
            Frontier found = new Frontier(land, true, pending.event.id);
            found.enemy = def.enemy;
            frontier.add(found);
            log("Found: " + def.name + " (" + def.text + "). Settle it before this event is resolved, or it is lost.");
        } else {
            frontier.add(new Frontier(land, false, -1));
            log("Scouts find the " + def.name + " (" + def.text + "). It lies face up until settled.");
        }
    }

    private void loseTerritory(Territory t) {
        if (t.cored) {
            t.cored = false;
            log("The " + t.def.name + " holds, but loses its core status.");
            return;
        }
        realm.remove(t);
        for (WonderDef w : t.wonders) builtWonders.remove(w);
        log("The " + t.def.name + " is lost" + (t.wonders.isEmpty() ? "!" : ", and with it " + String.join(", ", t.wonders.stream().map(w -> w.name).toList()) + "!"));
        for (Player p : players) {
            for (Building b : p.buildings) {
                int cap = capacity(p, b.def.id);
                if (b.slots > cap) log(p.name + "'s " + b.def.name + " is above what the land allows: " + (b.slots - Math.max(0, cap)) + " slots are inactive until there is room again.");
            }
        }
    }

    private void give(Player p, Map<String, Object> a) {
        Player to = other(p, a);
        EnumMap<Res, Integer> amt = Res.parse(a.get("resources"));
        int troops = Y.i(a, "army", 0);
        if (troops < 0 || troops > p.army - p.committed) throw new GameException("You have " + (p.army - p.committed) + " free troops.");
        pay(p, amt);
        amt.forEach((r, v) -> to.res.merge(r, v, Integer::sum));
        p.army -= troops;
        to.army += troops;
        log(p.name + " gives " + Res.describe(amt) + (troops > 0 ? " and " + troops + " troops" : "") + " to " + to.name + ".");
    }

    /** Giving cards needs Roman Roads: up to that many cards to one teammate for 1 action. */
    private void giveCards(Player p, Map<String, Object> a) {
        int most = mods(p).giveCards;
        if (most <= 0) throw new GameException("Giving cards needs the Roman Roads.");
        Player to = other(p, a);
        List<CardInst> cards = new ArrayList<>();
        for (Object o : Y.list(a.get("cards"))) {
            int id = Y.toInt(o);
            CardInst c = p.hand.stream().filter(x -> x.id == id).findFirst().orElseThrow(() -> new GameException("That card isn't in your hand."));
            if (!cards.contains(c)) cards.add(c);
        }
        if (cards.isEmpty()) throw new GameException("Choose the cards to give.");
        if (cards.size() > most) throw new GameException("You can give at most " + most + " cards per action.");
        p.hand.removeAll(cards);
        to.hand.addAll(cards);
        log(p.name + " sends " + plural(cards.size(), "card") + " along the roads to " + to.name + ".");
    }

    private Player other(Player p, Map<String, Object> a) {
        int to = Y.i(a, "to", -1);
        if (to < 0 || to >= players.size() || to == p.seat) throw new GameException("Pick another player.");
        return players.get(to);
    }

    private void deposit(Player p, Map<String, Object> a) {
        if (!civMods().sharedPool) throw new GameException("There is no shared pool yet.");
        EnumMap<Res, Integer> amt = Res.parse(a.get("resources"));
        pay(p, amt);
        amt.forEach((r, v) -> pool.merge(r, v, Integer::sum));
        log(p.name + " puts " + Res.describe(amt) + " in the shared pool.");
    }

    private void withdraw(Player p, Map<String, Object> a) {
        if (!civMods().sharedPool) throw new GameException("There is no shared pool yet.");
        EnumMap<Res, Integer> amt = Res.parse(a.get("resources"));
        payFromPool(amt);
        amt.forEach((r, v) -> p.res.merge(r, v, Integer::sum));
        log(p.name + " takes " + Res.describe(amt) + " from the shared pool.");
    }

    private void discard(Player p, Map<String, Object> a) {
        CardInst c = handCard(p, a);
        p.hand.remove(c);
        log(p.name + " discards " + c.def.name + ".");
    }

    private void pay(Player p, Map<Res, Integer> cost) {
        for (Map.Entry<Res, Integer> e : cost.entrySet()) {
            if (e.getValue() < 0) throw new GameException("Amounts can't be negative.");
            if (p.res.get(e.getKey()) < e.getValue()) throw new GameException("Not enough " + e.getKey().key() + " (needs " + Res.describe(cost) + ").");
        }
        cost.forEach((r, v) -> p.res.merge(r, -v, Integer::sum));
    }

    private void payFromPool(Map<Res, Integer> cost) {
        for (Map.Entry<Res, Integer> e : cost.entrySet()) {
            if (e.getValue() < 0) throw new GameException("Amounts can't be negative.");
            if (pool.get(e.getKey()) < e.getValue()) throw new GameException("Not enough " + e.getKey().key() + " in the shared pool.");
        }
        cost.forEach((r, v) -> pool.merge(r, -v, Integer::sum));
    }

    // ------------------------------------------------------------------------------------------------ responses

    private Pending pendingFor(Player p) {
        if (phase != Phase.EVENTS || pending == null) throw new GameException("No event is waiting for responses.");
        if (Boolean.TRUE.equals(pending.ready.get(p.seat))) throw new GameException("You have already passed on this event.");
        return pending;
    }

    private void respond(Player p, Map<String, Object> a) {
        Pending pe = pendingFor(p);
        CardInst c = handCard(p, a);
        if (!responds(c.def, pe.event.def)) throw new GameException(c.def.name + " doesn't work against " + pe.event.def.name + ".");
        pay(p, c.def.cost);
        p.hand.remove(c);
        for (Map<String, Object> e : c.def.effects) {
            String k = Effects.key(e);
            Object v = e.get(k);
            switch (k) {
                case "defense" -> pe.defenseBonus += Y.toInt(v);
                case "healthBonus" -> pe.healthBonus += Y.toInt(v);
                case "halve" -> pe.halve = true;
                case "cancel" -> pe.cancel = true;
                default -> applyImmediate(List.of(e), List.of(p), p, 1.0, false);
            }
        }
        pe.responses.add(p.name + ": " + c.def.name);
        log(p.name + " responds with " + c.def.name + ".");
    }

    private void troops(Player p, Map<String, Object> a) {
        Pending pe = pendingFor(p);
        if (!"invasion".equals(pe.event.def.kind)) throw new GameException("Troops can only be sent against an invasion.");
        int n = Y.i(a, "troops", 0);
        if (n < 0 || n > p.army - p.committed) throw new GameException("You have " + (p.army - p.committed) + " troops free.");
        pe.troops.put(p.seat, n);
    }

    private void decide(Player p, Map<String, Object> a) {
        Pending pe = pendingFor(p);
        if (pe.event.def.effects.stream().anyMatch(e -> e.containsKey("wonderGift"))) {
            try {
                pe.giftChoice = Res.of(Y.s(a, "resource", ""));
            } catch (IllegalArgumentException e) {
                throw new GameException("Choose one of the resources.");
            }
            return;
        }
        if (!"opportunity".equals(pe.event.def.kind) || pe.target != p.seat) throw new GameException("This choice isn't yours.");
        pe.accept = Y.b(a, "accept");
    }

    private void ready(Player p) {
        pendingFor(p).ready.put(p.seat, true);
        maybeResolve();
    }

    private void maybeResolve() {
        if (pending == null || pending.ready.values().contains(false)) return;
        resolvePending();
        openNextEvent();
    }

    /** Marks a player as (dis)connected. Away players' turns and responses are passed automatically. */
    public void setAway(int seat, boolean away) {
        Player p = players.get(seat);
        if (p.away == away) return;
        p.away = away;
        if (result == null && away) {
            if (phase == Phase.TURNS && !p.done) {
                endRoundFor(p);
            } else if (phase == Phase.EVENTS && pending != null) {
                pending.ready.put(seat, true);
                maybeResolve();
            } else if (phase == Phase.SETUP && setupOffers.containsKey(seat)) {
                chooseLand(p, Map.of("land", setupOffers.get(seat).get(0).id));
            } else if (phase == Phase.STARVATION && starving.containsKey(seat)) {
                losePopulation(p, starving.remove(seat));
                starvationDone();
            }
        }
        version++;
    }

    // ------------------------------------------------------------------------------------------------ resolving events

    private void resolvePending() {
        Pending pe = pending;
        CardInst ev = pe.event;
        CardDef d = ev.def;
        if (!pe.fromCrisis) drawnIndex++;
        if (pe.cancel) {
            loseFoundLands(ev.id);
            log(d.name + " is averted.");
            if (!d.helper) pastEvents.add(ev);
            return;
        }
        if (d.id.equals("hannibal_at_the_gates") && players.stream().anyMatch(x -> x.leader != null && x.leader.id.equals("hannibal"))) {
            // Hannibal is on your side: the crisis is called off, and his player is paid in influence instead
            for (Player x : players) {
                if (x.leader == null || !x.leader.id.equals("hannibal")) continue;
                x.res.merge(Res.INFLUENCE, 4, Integer::sum);
                log(d.name + " is cancelled: " + x.name + " has Hannibal as leader and gets +4 influence instead.");
            }
            pastEvents.add(ev);
            return;
        }
        if (d.lasts()) {
            // a lasting crisis: it starts now and acts again every round until it ends
            log("CRISIS IN EFFECT: " + d.name + " — " + d.text);
            ActiveCrisis c = new ActiveCrisis(ev);
            crises.add(c);
            tickCrisis(c);
            checkDefeat();
            return;
        }
        double factor = 1.0;
        if (pe.halve) factor *= 0.5;
        if (civMods().mitigate.contains(d.category) || civMods().mitigate.contains(d.id)) {
            factor *= 0.5;
            log("Your knowledge softens " + d.name + ".");
        }
        List<Player> targets = pe.target >= 0 ? List.of(players.get(pe.target)) : players;
        switch (d.kind) {
            case "raid" -> raid(pe, players.get(pe.target), factor);
            case "invasion" -> invasion(pe, factor);
            case "test" -> {
                int value = ("stability".equals(d.stat) ? stability : effectiveHealth()) + pe.healthBonus;
                int shortfall = Math.max(0, d.threshold - value);
                int times = (int) Math.floor(shortfall * factor);
                log(d.name + ": " + d.stat + " " + value + " against " + d.threshold
                        + (shortfall == 0 ? " — the civilization withstands it." : " — " + times + " times its losses."));
                for (int i = 0; i < times; i++) applyImmediate(d.perShortfall, targets, null, 1.0, "civ".equals(d.target));
                if (shortfall == 0) applyImmediate(d.effects, targets, null, 1.0, "civ".equals(d.target));
            }
            case "opportunity" -> {
                Player t = players.get(pe.target);
                boolean canPay = true;
                for (Res r : Res.values()) if (t.res.get(r) < d.offerCost.get(r)) canPay = false;
                if (Boolean.TRUE.equals(pe.accept) && canPay) {
                    pay(t, d.offerCost);
                    log(t.name + " accepts: pays " + Res.describe(d.offerCost) + ".");
                    applyImmediate(d.effects, List.of(t), t, 1.0, false);
                } else {
                    log(t.name + " lets the opportunity pass.");
                }
            }
            default -> applyImmediate(d.effects.stream().filter(x -> !x.containsKey("discover")).toList(), targets, null, factor, "civ".equals(d.target));
        }
        loseFoundLands(ev.id);
        if (d.persistent) {
            persistentEvents.add(ev);
            log(d.name + " lingers until lifted (" + Res.describe(d.cleanseCost) + ").");
        } else if (greatWorkReturns) {
            greatWorkReturns = false;
            intoFutureDeck(ev);
        } else if (!d.helper) {
            pastEvents.add(ev);
        }
        checkDefeat();
    }

    /** One round of a lasting crisis: its stage for this round plus its every-round effects, then the end check. */
    private void tickCrisis(ActiveCrisis c) {
        CardDef d = c.card.def;
        if (crisisOver(c)) {
            endCrisis(c);
            return;
        }
        List<Map<String, Object>> now = new ArrayList<>();
        if (c.roundsDone < d.stages.size()) now.addAll(d.stages.get(c.roundsDone));
        now.addAll(d.everyRound);
        c.roundsDone++;
        double factor = civMods().mitigate.contains(d.category) || civMods().mitigate.contains(d.id) ? 0.5 : 1.0;
        log(d.name + ", round " + c.roundsDone + " of " + d.lastsRounds + (factor < 1 ? " (softened by your knowledge)" : "") + ".");
        List<Player> targets = "one".equals(d.target) ? List.of(players.get(rng.nextInt(players.size()))) : players;
        applyImmediate(now, targets, null, factor, "civ".equals(d.target));
        if (crisisOver(c)) endCrisis(c);
    }

    private boolean crisisOver(ActiveCrisis c) {
        CardDef d = c.card.def;
        if (c.roundsDone >= d.lastsRounds) return true;
        Object h = d.endWhen.get("health");
        if (h != null && effectiveHealth() >= Y.toInt(h)) return true;
        Object st = d.endWhen.get("stability");
        return st != null && stability >= Y.toInt(st);
    }

    private void endCrisis(ActiveCrisis c) {
        if (!crises.remove(c)) return;
        pastEvents.add(c.card);
        log("The crisis " + c.card.def.name + " is over.");
    }

    /** Total military strength the players could field now (free troops) plus team-wide invasion defense. */
    public int teamStrength() {
        int s = civMods().invasionDefense;
        for (Player p : players) s += fighting(p, Math.max(0, p.army - p.committed));
        return s;
    }

    private void raid(Pending pe, Player t, double factor) {
        CardDef d = pe.event.def;
        int defense = fighting(t, Math.max(0, t.army - t.committed)) + mods(t).raidDefense + pe.defenseBonus;
        int s = pe.strength;
        // the troops that fight (up to the raid's strength) are spent; half of them, rounded up, are lost
        int spent = Math.min(Math.max(0, t.army - t.committed), s);
        int lost = (spent + 1) / 2;
        if (defense >= s) {
            t.army -= lost;
            log(t.name + " drives off " + d.name + " (defense " + defense + " vs " + s + ")" + (lost > 0 ? ", but even a win costs troops: " + spent + " troops fought and " + lost + " are lost." : "."));
            return;
        }
        int shortfall = s - defense;
        int times = (int) Math.floor(shortfall * factor);
        t.army -= lost;
        log(d.name + " overwhelms " + t.name + " (defense " + defense + " vs " + s + "): " + times + " times its losses"
                + (lost > 0 ? ", " + lost + " troops lost." : "."));
        for (int i = 0; i < times; i++) applyImmediate(d.perShortfall, List.of(t), null, 1.0, false);
        if (times > 0) {
            stability--;
            log("The raid shakes the civilization. Stability -1 (now " + stability + ").");
        }
    }

    /** Draws {@code n} cards from the enemy deck and adds up their strength; they are shuffled back into it afterwards. */
    private List<Integer> drawEnemies(int n, String what) {
        if (n <= 0 || enemyDeck.isEmpty()) return List.of();
        List<Integer> drawn = new ArrayList<>();
        while (drawn.size() < n) {
            List<Integer> bag = new ArrayList<>(enemyDeck);
            Collections.shuffle(bag, rng);
            for (int i = 0; i < bag.size() && drawn.size() < n; i++) drawn.add(bag.get(i));
        }
        int sum = drawn.stream().mapToInt(Integer::intValue).sum();
        log(what + ": " + drawn + " = " + sum + " strength (the cards go back into the enemy deck).");
        return drawn;
    }

    /** One more card in the enemy deck. */
    private void addEnemyCards(int strength, int count) {
        for (int i = 0; i < count; i++) enemyDeck.add(strength);
        log("The enemy deck gains " + (count == 1 ? "a strength-" + strength + " card" : count + " strength-" + strength + " cards") + ".");
    }

    private void invasion(Pending pe, double factor) {
        CardDef d = pe.event.def;
        threat = 0;                                                   // the massed enemies were drawn when the invasion came
        int sent = pe.troops.values().stream().mapToInt(Integer::intValue).sum();
        int total = pe.troops.entrySet().stream().mapToInt(en -> fighting(players.get(en.getKey()), en.getValue())).sum() + pe.defenseBonus + civMods().invasionDefense;
        int s = pe.strength;
        pe.troops.forEach((seat, n) -> players.get(seat).committed += n);
        // the troops spent (up to the invasion's strength) lose half, rounded up, split between the senders
        int spent = Math.min(sent, s);
        int casualties = (spent + 1) / 2;
        distributeCasualties(pe.troops, casualties, sent);
        if (total >= s) {
            log("The united army (" + total + ") repels " + d.name + " (" + s + "), losing " + casualties + " troops.");
            return;
        }
        int shortfall = s - total;
        int times = (int) Math.floor(shortfall * factor);
        log(d.name + " (" + s + ") breaks through the defenders (" + total + "): " + casualties + " troops lost, " + times + " times its losses.");
        for (int i = 0; i < times; i++) applyImmediate(d.perShortfall, players, null, 1.0, true);
        int lost = territoriesLost(s, total);
        if (lost > 1) log("The enemy is far stronger: " + lost + " territories are struck.");
        for (int i = 0; i < lost && !realm.isEmpty(); i++) loseTerritory(realm.get(rng.nextInt(realm.size())));
        if (times > 0) {
            stability -= 2;
            log("The invasion shakes the civilization. Stability -2 (now " + stability + ").");
        }
    }

    /** Territories an invasion takes when it breaks through: one, or one for every whole time its strength is the defense (15 vs 10: 1, 20 vs 10: 2, 30 vs 10: 3). */
    public static int territoriesLost(int strength, int defense) {
        return Math.max(1, strength / Math.max(1, defense));
    }

    /** Splits casualties between senders in proportion to the troops each sent (largest remainder). */
    private void distributeCasualties(Map<Integer, Integer> troops, int casualties, int sent) {
        if (sent == 0 || casualties == 0) return;
        Map<Integer, Integer> loss = new LinkedHashMap<>();
        int given = 0;
        for (Map.Entry<Integer, Integer> e : troops.entrySet()) {
            int l = e.getValue() * casualties / sent;
            loss.put(e.getKey(), l);
            given += l;
        }
        List<Integer> order = new ArrayList<>(troops.keySet());
        order.sort((x, y) -> Double.compare(frac(troops.get(y), casualties, sent), frac(troops.get(x), casualties, sent)));
        for (int i = 0; given < casualties && i < order.size(); i++, given++) loss.merge(order.get(i), 1, Integer::sum);
        loss.forEach((seat, l) -> players.get(seat).army -= Math.min(l, players.get(seat).army));
    }

    private static double frac(int n, int casualties, int sent) {
        double x = n * (double) casualties / sent;
        return x - Math.floor(x);
    }

    // ------------------------------------------------------------------------------------------------ effects

    /**
     * Applies immediate effects. Losses are multiplied by {@code factor} (rounded down). With {@code civWide},
     * Population losses are spread over the civilization (largest first) instead of hitting each target.
     */
    /** The great wonder nearest completion that still needs {@code r} (null {@code r}: any resource), or null. */
    private WonderProgress nearestWonder(Res r) {
        WonderProgress best = null;
        int bestLeft = Integer.MAX_VALUE;
        for (WonderProgress w : greatWonders) {
            if (w.done) continue;
            EnumMap<Res, Integer> need = w.def.cost(players.size());
            int left = 0;
            for (Res x : Res.values()) left += Math.max(0, need.get(x) - w.paid.get(x));
            if (left == 0 || (r != null && need.get(r) - w.paid.get(r) <= 0)) continue;
            if (left < bestLeft) { best = w; bestLeft = left; }
        }
        return best;
    }

    /** Great Work: n of ONE resource into the great wonder nearest completion that needs it; what it does not need is lost. With no wonder being built, every player gets +1 production and the card goes back into the future events. */
    private void giveToWonder(int n, Res chosen) {
        if (nearestWonder(null) == null) {
            for (Player p : players) p.res.merge(Res.PRODUCTION, 1, Integer::sum);
            greatWorkReturns = true;
            log("No great wonder is being built: every player gets +1 production, and Great Work goes back into the future events.");
            return;
        }
        Res pick = chosen;
        if (pick == null) {                                   // no choice made: the kind the nearest wonder needs most
            WonderProgress w = nearestWonder(null);
            EnumMap<Res, Integer> need = w.def.cost(players.size());
            int most = 0;
            for (Res x : Res.values()) if (need.get(x) - w.paid.get(x) > most) { most = need.get(x) - w.paid.get(x); pick = x; }
        }
        WonderProgress best = nearestWonder(pick);
        if (best == null) {
            log("Great Work: no great wonder needs " + pick.key() + ", so the " + n + " are lost.");
            return;
        }
        EnumMap<Res, Integer> need = best.def.cost(players.size());
        int add = Math.min(n, need.get(pick) - best.paid.get(pick));
        best.paid.merge(pick, add, Integer::sum);
        log("Great Work: " + add + " " + pick.key() + " go into " + best.def.name + (n > add ? "; the other " + (n - add) + " are lost." : "."));
        if (best.paid.equals(need)) completeWonder(best, players.get(0), -1);
    }

    /** Action cards give their food and production times the era number (Prehistoric 1, Ancient 2, Classical 3). */
    private List<Map<String, Object>> scaledByEra(List<Map<String, Object>> effects) {
        int times = eraIndex + 1;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> e : effects) {
            if (!e.containsKey("gain")) { out.add(e); continue; }
            Map<String, Object> g = new LinkedHashMap<>();
            Res.parse(e.get("gain")).forEach((r, n) -> {
                if (n != 0) g.put(r.key(), (r == Res.FOOD || r == Res.PRODUCTION) ? n * times : n);
            });
            out.add(Map.of("gain", g));
        }
        return out;
    }

    private void applyImmediate(List<Map<String, Object>> effects, List<Player> targets, Player actor, double factor, boolean civWide) {
        for (Map<String, Object> e : effects) {
            String k = Effects.key(e);
            Object v = e.get(k);
            switch (k) {
                case "gainChoice" -> {
                    Map<String, Object> gc = Y.map(v);
                    List<?> opts = (List<?>) gc.get("resources");
                    String pick = gainChoice != null && opts.contains(gainChoice) ? gainChoice : null;
                    if (pick == null) {                                       // no choice made (a bot): the one the player has least of
                        pick = String.valueOf(opts.get(0));
                        for (Object o : opts) if (actor != null && actor.res.get(Res.valueOf(String.valueOf(o).toUpperCase())) < actor.res.get(Res.valueOf(pick.toUpperCase()))) pick = String.valueOf(o);
                    }
                    EnumMap<Res, Integer> m = Res.empty();
                    m.put(Res.valueOf(pick.toUpperCase()), Y.toInt(gc.get("amount")));
                    for (Player p : targets) m.forEach((r, n) -> p.res.merge(r, n, Integer::sum));
                    log(names(targets) + " gain " + Res.describe(m) + ".");
                }
                case "gain" -> {
                    EnumMap<Res, Integer> m = Res.parse(v);
                    for (Player p : targets) m.forEach((r, n) -> p.res.merge(r, n, Integer::sum));
                    log(names(targets) + " gain " + Res.describe(m) + ".");
                }
                case "lose" -> {
                    EnumMap<Res, Integer> m = Res.parse(v);
                    m.replaceAll((r, n) -> (int) Math.floor(n * factor));
                    for (Player p : targets) m.forEach((r, n) -> p.res.put(r, Math.max(0, p.res.get(r) - n)));
                    if (!Res.isZero(m)) log(names(targets) + " lose " + Res.describe(m) + ".");
                }
                case "population" -> {
                    int n = Y.toInt(v);
                    if (n >= 0) {
                        for (Player p : targets) addPopulation(p, n);
                        log(names(targets) + " gain " + n + " Population.");
                    } else {
                        int loss = (int) Math.floor(-n * factor);
                        if (loss == 0) break;
                        if (civWide) {
                            for (int i = 0; i < loss; i++) {
                                Player most = players.stream().max((a, b) -> a.population() - b.population()).orElseThrow();
                                if (most.population() == 0) break;
                                losePopulation(most, 1);
                            }
                            log("The civilization loses " + loss + " Population.");
                        } else {
                            for (Player p : targets) losePopulation(p, loss);
                            log(names(targets) + " lose " + loss + " Population.");
                        }
                    }
                }
                case "army" -> {
                    int n = Y.toInt(v);
                    if (n < 0) n = -(int) Math.floor(-n * factor);
                    for (Player p : targets) p.army = Math.max(0, p.army + n);
                    if (n != 0) log(names(targets) + (n > 0 ? " gain " : " lose ") + Math.abs(n) + " troops.");
                }
                case "stability" -> {
                    int n = Y.toInt(v);
                    if (n < 0) n = -(int) Math.floor(-n * factor);
                    stability += n;
                    if (n != 0) log("Stability " + (n > 0 ? "+" : "") + n + " (now " + stability + ").");
                }
                case "health" -> {
                    int n = Y.toInt(v);
                    if (n < 0) n = -(int) Math.floor(-n * factor);
                    health = Math.max(0, health + n);
                    if (n != 0) log("Health " + (n > 0 ? "+" : "") + n + " (now " + health + ").");
                }
                case "draw" -> {
                    for (Player p : actor == null ? targets : List.of(actor)) for (int i = 0; i < Y.toInt(v); i++) drawFromEraDeck(p);
                }
                case "wonderGift" -> giveToWonder(Y.toInt(v), pending == null ? null : pending.giftChoice);
                case "extraActions" -> {
                    if (actor != null && phase == Phase.TURNS) actor.actions += Y.toInt(v);
                }
                case "addCrisis" -> addCrisis(String.valueOf(v));
                case "threat" -> {
                    threat += Y.toInt(v);
                    log("+" + Y.toInt(v) + " enemies massing (now " + threat + ").");
                }
                case "enemyCard" -> {
                    if (v instanceof Map<?, ?>) {
                        Map<String, Object> m = Y.map(v);
                        addEnemyCards(Y.i(m, "strength", 1), Y.i(m, "count", 1));
                    } else addEnemyCards(Y.toInt(v), 1);
                }
                case "invadeIfStronger" -> {
                    int team = teamStrength();
                    if (threat > team) {
                        log("The massing enemies (" + threat + ") outnumber the tribe's strength (" + team + "): they invade!");
                        attacks.add(new Attack(inst(content.cards.get(String.valueOf(v))), -1, 0));
                    }
                }
                case "raidAll" -> {
                    Map<String, Object> m = Y.map(v);
                    CardDef raid = content.cards.get(Y.s(m, "card", ""));
                    for (Player p : players) attacks.add(new Attack(inst(raid), p.seat, Y.i(m, "strength", 0)));
                    log(raid.name + " strike every player.");
                }
                case "invasion" -> attacks.add(new Attack(inst(content.cards.get(String.valueOf(v))), -1, 0));
                case "healthTest" -> {
                    Map<String, Object> m = Y.map(v);
                    int shortfall = Math.max(0, Y.i(m, "threshold", 0) - effectiveHealth());
                    int loss = (int) Math.floor(shortfall * Y.i(m, "populationLoss", 1) * factor);
                    log("Health " + effectiveHealth() + " against " + Y.i(m, "threshold", 0) + (loss == 0 ? ": no one dies." : ": " + loss + " Population lost."));
                    for (int i = 0; i < loss; i++) {
                        Player most = players.stream().max((x, y) -> x.population() - y.population()).orElseThrow();
                        if (most.population() == 0) break;
                        losePopulation(most, 1);
                    }
                }
                case "enemy" -> {
                    Map<String, Object> m = Y.map(v);
                    int each = Y.i(m, "each", 0), one = Y.i(m, "one", 0);
                    if (frontier.isEmpty()) break;
                    if (each > 0) {
                        for (Frontier f : frontier) f.enemy += each;
                        log("Every face-up land gains " + each + " enemy strength.");
                    }
                    if (one > 0) {
                        Frontier f = frontier.get(rng.nextInt(frontier.size()));
                        f.enemy += one;
                        log("The " + f.land.def.name + " gains " + one + " enemy strength (now " + f.enemy + ").");
                    }
                }
                case "removeLand" -> {
                    List<Frontier> faceUp = frontier.stream().filter(f -> !f.fromEvent && !f.opened).toList();
                    for (int i = 0; i < Y.toInt(v) && !faceUp.isEmpty(); i++) {
                        Frontier f = faceUp.get(rng.nextInt(faceUp.size()));
                        frontier.remove(f);
                        log("The " + f.land.def.name + " is claimed by others" + (Res.isZero(f.paid) && f.troopsPaid == 0 ? "." : "; what was sent toward it is lost."));
                        faceUp = frontier.stream().filter(x -> !x.fromEvent && !x.opened).toList();
                    }
                    refillLands();
                }
                case "discover" -> {
                    if (v instanceof Number num) {
                        for (int i = 0; i < num.intValue() && !worldDeck.isEmpty(); i++) discover(worldDeck.get(0).def);
                    } else {
                        TerritoryDef t = content.territories.get(String.valueOf(v));
                        if (t != null) discover(t);
                    }
                }
                case "civilWar" -> {
                    List<Territory> cores = realm.stream().filter(t -> t.cored).toList();
                    List<Territory> pool = cores.isEmpty() ? realm : cores;
                    log("Civil war breaks out!");
                    if (!pool.isEmpty()) loseTerritory(pool.get(rng.nextInt(pool.size())));
                }
                case "colony" -> {
                    for (int i = 0; i < Y.toInt(v) && !worldDeck.isEmpty(); i++) {
                        Territory land = worldDeck.remove(0);
                        Frontier f = new Frontier(land, false, -1);
                        f.opened = true;
                        frontier.add(f);
                        log("A free colony: the " + land.def.name + " (" + land.def.text + ") is open for settling. Anyone can send resources, troops and settlers to it (1 action each).");
                    }
                    refillLands();
                }
                case "destroyBuilding" -> {
                    int n = (int) Math.floor(Y.toInt(v) * factor);
                    for (Player p : targets) {
                        for (int i = 0; i < n && !p.buildings.isEmpty(); i++) {
                            // the building with the fewest workers loses a level (its slots); workers without a slot go idle
                            Building b = p.buildings.stream().min((x, y) -> x.workers - y.workers).orElseThrow();
                            b.slots -= b.def.slots;
                            int out = Math.max(0, b.workers - Math.max(0, b.slots));
                            b.workers -= out;
                            p.idle += out;
                            if (b.slots <= 0) {
                                p.buildings.remove(b);
                                log(p.name + "'s " + b.def.name + " is destroyed" + (out > 0 ? "; its workers are idle." : "."));
                            } else {
                                log(p.name + "'s " + b.def.name + " is damaged: down to " + b.slots + " worker slots" + (out > 0 ? "; " + out + " workers are idle." : "."));
                            }
                        }
                    }
                }
                case "freeBuilding" -> {
                    BuildingDef b = content.buildings.get(String.valueOf(v));
                    for (Player p : targets) addBuilding(p, b); // only where the land has room
                    log(names(targets) + " get a free " + b.name + " level.");
                }
                default -> { /* lasting and response effects are handled elsewhere */ }
            }
        }
    }

    private String names(List<Player> ps) {
        if (ps.size() == players.size() && ps.size() > 1) return "All players";
        return String.join(", ", ps.stream().map(p -> p.name).toList());
    }

    private void addCrisis(String which) {
        CardInst c = null;
        if ("random".equals(which) || which.isBlank()) {
            if (!crisisPile.isEmpty()) c = crisisPile.remove(0);
        } else {
            for (CardInst x : crisisPile) if (x.def.id.equals(which)) c = x;
            if (c != null) crisisPile.remove(c);
            else if (content.cards.containsKey(which)) c = inst(content.cards.get(which));
        }
        if (c == null) return;
        intoFutureDeck(c);
        log("CRISIS: " + c.def.name + " is added to the future deck!");
    }

    /** Builds a building, or adds a level (more worker slots) to the one of that type the player already has. */
    private Building addBuilding(Player p, BuildingDef def) {
        Building b = p.ofType(def.id);
        int room = capacity(p, def.id) - (b == null ? 0 : b.slots);
        if (room <= 0) return b;
        if (b != null) {
            b.slots += Math.min(def.slots, room);
            return b;
        }
        b = new Building(nextId++, def);
        b.slots = Math.min(def.slots, room);
        p.buildings.add(b);
        return b;
    }

    /** New Population fills free worker slots (first building first), the rest is idle. */
    /** The building a player chose for the person a card brings (set while that card is played). */
    private Building popInto;
    private Player popFor;

    private void addPopulation(Player p, int n) {
        for (int i = 0; i < n; i++) {
            Building free = null;
            if (popInto != null && popFor == p && popInto.workers < activeSlots(p, popInto)) free = popInto;     // the building the player chose
            if (free == null) free = p.buildings.stream().filter(b -> b.workers < activeSlots(p, b)).findFirst().orElse(null);
            if (free != null) free.workers++; else p.idle++;
        }
    }

    /** People are lost one by one, but never the last one: if the last person would go, the tribe loses 1 Stability instead. */
    private void losePopulation(Player p, int n) {
        boolean spared = false;
        for (int i = 0; i < n; i++) {
            if (p.population() <= 1) { spared = true; break; }
            if (p.idle > 0) {
                p.idle--;
                continue;
            }
            Building b = p.buildings.stream().max((x, y) -> x.workers - y.workers).orElse(null);
            if (b == null || b.workers == 0) break;
            b.workers--;
        }
        if (spared) {
            stability--;
            log(p.name + "'s last person is spared. Stability -1 instead (now " + stability + ").");
        }
    }

    // ------------------------------------------------------------------------------------------------ queries

    /** Technologies are global: every player gets the lasting effects of every tech researched by anyone. */
    public Mods mods(Player p) {
        Mods m = new Mods();
        for (Player o : players) for (CardDef t : o.techs) m.add(effectsFor(p, t));
        for (CardDef w : p.minorWonders) if (!obsolete(w)) m.add(effectsFor(p, w));
        for (Trade t : trades) if (t.host == p.seat && t.def.tradeSlot && !obsolete(t.def)) m.add(t.def.effects.stream().filter(Effects::needsSlot).toList());
        if (p.leader != null) m.add(p.leader.effects);
        for (WonderDef w : builtWonders) if (!obsolete(w)) m.add(w.effects);
        for (CardInst e : persistentEvents) m.add(e.def.ongoing);
        for (EraBoon b : eraBoons) m.add(b.def().effects);
        for (Territory t : realm) m.add(t.def.effects);
        m.perTerritory.forEach((r, n) -> m.income.merge(r, n * realm.size(), Integer::sum));
        return m;
    }

    /** Everything that adds lasting effects for a player, by name: techs (everyone's), their minor wonders, their great person, built wonders, lasting events, territories. */
    public List<Map.Entry<String, List<Map<String, Object>>>> effectSources(Player p) {
        List<Map.Entry<String, List<Map<String, Object>>>> out = new ArrayList<>();
        for (Player o : players) for (CardDef t : o.techs) out.add(Map.entry(t.name, effectsFor(p, t)));
        for (CardDef w : p.minorWonders) if (!obsolete(w)) out.add(Map.entry(w.name, effectsFor(p, w)));
        for (Trade t : trades) if (t.host == p.seat && t.def.tradeSlot && !obsolete(t.def)) out.add(Map.entry(t.def.name, t.def.effects.stream().filter(Effects::needsSlot).toList()));
        if (p.leader != null) out.add(Map.entry(p.leader.name, p.leader.effects));
        for (WonderDef w : builtWonders) if (!obsolete(w)) out.add(Map.entry(w.name, w.effects));
        for (CardInst e : persistentEvents) out.add(Map.entry(e.def.name, e.def.ongoing));
        for (EraBoon b : eraBoons) out.add(Map.entry(b.def().name, b.def().effects));
        for (Territory t : realm) out.add(Map.entry(t.def.name, t.def.effects));
        return out;
    }

    /** Whether a card's building bonuses (per worker, income) need an upgrade slot to work. */
    public boolean slottable(CardDef c) {
        return !c.tradeSlot && (c.type == CardType.TECH || c.type == CardType.MINOR_WONDER) && (!c.bonus.isEmpty() || c.effects.stream().anyMatch(Effects::needsSlot));
    }

    /** The researched techs and the player's own minor wonders that make a building better and are not in a slot yet. */
    public List<CardDef> slottable(Player p) {
        java.util.LinkedHashSet<CardDef> usable = new java.util.LinkedHashSet<>();
        for (Player o : players) usable.addAll(o.techs);
        usable.addAll(p.minorWonders);
        List<CardDef> out = new ArrayList<>();
        for (CardDef c : usable) if (slottable(c) && !isSlotted(p, c)) out.add(c);
        return out;
    }

    /** Where a card's bonus goes: "warriors" (army effects), else "building". */
    public String slotKind(CardDef c) {
        return Stream.concat(c.effects.stream(), c.bonus.stream()).anyMatch(e -> Effects.UNIT_KEYS.contains(Effects.key(e))) ? "warriors" : "building";
    }

    /** Whether the card sits in any of the player's slots (a building, the warriors or the population). */
    public boolean isSlotted(Player p, CardDef c) {
        return slottedIn(p, c) != null || p.warriorUpgrades.contains(c) || p.populationUpgrades.contains(c);
    }

    /** The building of {@code p} that has the card in an upgrade slot, or null. */
    public Building slottedIn(Player p, CardDef c) {
        for (Building b : p.buildings) if (b.upgrades.contains(c)) return b;
        return null;
    }

    /** The effects of a tech or minor wonder that work for {@code p}: rule changes always, building bonuses only while slotted ({@code p == null}: rules only). */
    public List<Map<String, Object>> effectsFor(Player p, CardDef c) {
        if (c.tradeSlot) {              // its owner always has the rule changes; the income goes to whoever's trade slot it is in
            return Stream.concat(c.effects.stream().filter(e -> !Effects.needsSlot(e)), c.global.stream()).toList();
        }
        if (!slottable(c)) return c.global.isEmpty() ? c.effects : Stream.concat(c.effects.stream(), c.global.stream()).toList();
        List<Map<String, Object>> out = new ArrayList<>();
        boolean in = p != null && isSlotted(p, c);
        for (Map<String, Object> e : c.effects) if (in || !Effects.needsSlot(e)) out.add(e);
        out.addAll(c.global);
        if (in) out.addAll(c.bonus);
        return out;
    }

    /** Puts a researched tech or one of your minor wonders into a free upgrade slot of one of your buildings. Free. */
    private void slot(Player p, Map<String, Object> a) {
        String id = Y.s(a, "card", "");
        CardDef d = null;
        for (Player o : players) for (CardDef t : o.techs) if (t.id.equals(id)) d = t;
        for (CardDef w : p.minorWonders) if (w.id.equals(id)) d = w;
        if (d == null) throw new GameException("That card isn't one you can use.");
        if (!slottable(d)) throw new GameException(d.name + " needs no upgrade slot.");
        if (isSlotted(p, d)) throw new GameException(d.name + " is already in one of your slots.");
        String target = String.valueOf(a.get("building"));
        if (target.equals("warriors") || target.equals("population")) {
            boolean war = target.equals("warriors");
            if (!slotKind(d).equals(war ? "warriors" : "population")) throw new GameException(d.name + " doesn't fit " + (war ? "the warriors" : "the population") + ".");
            List<CardDef> list = war ? p.warriorUpgrades : p.populationUpgrades;
            if (list.size() >= unitSlotCount(p, target)) throw new GameException("The " + target + " have no free bonus slot.");
            list.add(d);
            log(p.name + " puts " + d.name + " into the " + target + ".");
            return;
        }
        if (!slotKind(d).equals("building")) throw new GameException(d.name + " is for your warriors, not a building.");
        Building b = p.buildings.stream().filter(x -> x.id == Y.i(a, "building", -1)).findFirst().orElseThrow(() -> new GameException("You have no such building."));
        if (b.upgrades.size() >= upgradeSlotCount(p, b)) throw new GameException("The " + b.def.name + " has no free upgrade slot.");
        if (!d.slotIn.isEmpty() && !d.slotIn.contains(b.def.id)) throw new GameException(d.name + " only fits " + d.slotIn.stream().map(x -> content.buildings.get(x).name).collect(Collectors.joining(" or ")) + ".");
        b.upgrades.add(d);
        log(p.name + " puts " + d.name + " into the " + b.def.name + ".");
    }

    /** Bonus slots of a building: its own, plus what technologies add to every building of its type. */
    public int upgradeSlotCount(Player p, Building b) {
        return b.def.upgradeSlots + mods(p).upgradeSlots.getOrDefault(b.def.id, 0);
    }

    /** Bonus slots of the army ("warriors") or the idle people ("population"): the rule's, plus what technologies add. */
    public int unitSlotCount(Player p, String kind) {
        return content.rules.unitSlots.getOrDefault(kind, 0) + mods(p).unitSlots.getOrDefault(kind, 0);
    }

    /** Takes a card out of its upgrade slot (1 action). */
    private void unslot(Player p, Map<String, Object> a) {
        String id = Y.s(a, "card", "");
        for (List<CardDef> list : List.of(p.warriorUpgrades, p.populationUpgrades)) {
            for (CardDef c : list) {
                if (c.id.equals(id)) {
                    list.remove(c);
                    log(p.name + " takes " + c.name + " out of its slot.");
                    return;
                }
            }
        }
        for (Building b : p.buildings) {
            for (CardDef c : b.upgrades) {
                if (c.id.equals(id)) {
                    b.upgrades.remove(c);
                    log(p.name + " takes " + c.name + " out of the " + b.def.name + ".");
                    return;
                }
            }
        }
        throw new GameException("That card isn't in one of your buildings.");
    }

    /** Lasting effects that any player has, for team-wide things (shared pool, mitigations). */
    public Mods civMods() {
        Mods m = new Mods();
        for (Player p : players) {
            for (CardDef t : p.techs) m.add(effectsFor(null, t));
            for (CardDef w : p.minorWonders) if (!obsolete(w)) m.add(effectsFor(null, w));
            // a leader like Tomyris defends the whole team
            if (p.leader != null) for (Map<String, Object> e : p.leader.effects) if (e.containsKey("invasionDefense")) m.add(e);
        }
        for (WonderDef w : builtWonders) if (!obsolete(w)) m.add(w.effects);
        for (EraBoon b : eraBoons) m.add(b.def().effects);
        for (Territory t : realm) m.add(t.def.effects);
        // the health of the world also counts what a slotted card gives (Fire)
        for (Player p : players) {
            List<CardDef> slotted = new ArrayList<>(p.warriorUpgrades);
            slotted.addAll(p.populationUpgrades);
            for (Building b : p.buildings) slotted.addAll(b.upgrades);
            for (CardDef c : slotted) for (Map<String, Object> e : c.bonus) if (e.containsKey("healthMod")) m.add(e);
        }
        return m;
    }

    /** A wonder that belongs to an earlier era's way of life (e.g. Nomadic Living) stops working after that era. */
    public boolean obsolete(WonderDef w) {
        return pastEra(w.obsoleteAfter);
    }

    /** A minor wonder (like The First Religion) can stop working after an era too. */
    public boolean obsolete(CardDef c) {
        return pastEra(c.obsoleteAfter);
    }

    private boolean pastEra(String era) {
        if (era == null) return false;
        for (int i = 0; i < content.eras.size(); i++) if (content.eras.get(i).id.equals(era)) return eraIndex > i;
        return false;
    }

    public int handLimit(Player p) {
        return Math.max(0, content.rules.handLimit + mods(p).handLimit);
    }

    /** 1 point for every science (technology) card played. */
    public int sciencePoints;

    /** The final score: victory points from the great wonders the team built, +1 per territory of the realm. */
    public int score() {
        int vp = realm.size() + sciencePoints;
        for (WonderDef w : builtWonders) vp += w.victoryPoints;
        return vp;
    }

    private boolean checkDefeat() {
        if (result != null) return true;
        if (stability <= 0) {
            end("defeat", "Stability collapsed.");
            return true;
        }
        if (realm.isEmpty()) {
            end("defeat", "The last of the realm's land was lost.");
            return true;
        }
        if (players.stream().allMatch(p -> p.population() == 0)) {
            end("defeat", "No people are left.");
            return true;
        }
        return false;
    }

    private void end(String result, String reason) {
        this.result = result;
        this.endReason = reason;
        phase = Phase.OVER;
        pending = null;
        log((result.equals("victory") ? "VICTORY: " : "DEFEAT: ") + reason + " Score: " + score() + ".");
        snapshot("game over");
    }

    private static String plural(int n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }

    /** An event that resolved at once (no one could respond): shown to everyone as a pop-up. */
    public static final class Notice {
        public final int seq, target;
        public final CardInst card;
        public final List<String> lines;

        Notice(int seq, CardInst card, int target, List<String> lines) {
            this.seq = seq;
            this.card = card;
            this.target = target;
            this.lines = lines;
        }
    }

    public final List<Notice> notices = new ArrayList<>();
    private int noticeSeq;
    private List<String> collect;

    /** When set (by the balance simulation), every log line is kept here, uncut. */
    List<String> audit;

    // ---- the detailed game journal (kept only for real rooms, for export) ----
    public boolean journalOn;
    public long seed;
    public final List<Map<String, Object>> journal = new ArrayList<>();

    private Map<String, Object> entry(String kind) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("n", journal.size() + 1);
        e.put("round", round);
        e.put("era", eraIndex);
        e.put("phase", phase.name().toLowerCase());
        e.put("kind", kind);
        return e;
    }

    /** Everything on the table, as a player at seat 0 sees it, plus every hand. */
    private void snapshot(String why) {
        if (!journalOn) return;
        Map<String, Object> e = entry("snapshot");
        e.put("why", why);
        Map<String, Object> v = new LinkedHashMap<>(View.of(this, 0));
        v.remove("log");
        v.remove("version");
        e.put("table", v);
        Map<String, Object> hands = new LinkedHashMap<>();
        for (Player p : players) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("hand", p.hand.stream().map(c -> c.def.name).toList());
            h.put("resources", View.res(p.res));
            h.put("leader", p.leader == null ? null : p.leader.name);
            h.put("pendingLeader", p.pendingLeader == null ? null : p.pendingLeader.name);
            hands.put(p.name, h);
        }
        e.put("players", hands);
        journal.add(e);
    }

    void log(String s) {
        if (audit != null) audit.add(s);
        if (collect != null) collect.add(s);
        if (journalOn) {
            Map<String, Object> e = entry("log");
            e.put("text", s);
            journal.add(e);
        }
        log.add(s);
        if (log.size() > 400) log.remove(0);
    }
}
