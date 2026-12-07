package com.timewar.core;

import com.timewar.core.Data.Card;
import com.timewar.core.Data.Goal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Timewar: 2-4 players fight for control of the timeline. The board is twelve nations in three eras (a nation in one
 * era is a battlefield). Agents gather power on battlefields; 5 power on a battlefield is a point. Win with enough points
 * and two of your three secret goals. Plain Java, one thread at a time (the room synchronizes).
 */
public final class Game {
    public static final int CAP = 6, TARGET_POINTS = 5, MAX_ROUNDS = 20, HAND_LIMIT = 4, START_GOLD = 2, MAX_EXTRA_AGENTS = 9;

    public enum Phase { TURN, FINISHED }

    public static final class Agent {
        public final int id, owner;
        public int era;
        /** The nation it stands in, or null while in the reserve. */
        public String at;
        public boolean acted;

        Agent(int id, int owner, int era) {
            this.id = id;
            this.owner = owner;
            this.era = era;
        }
    }

    public static final class Cell {
        public int neutral;
        public final int[] own;

        Cell(int neutral, int players) {
            this.neutral = neutral;
            own = new int[players];
        }

        int total() {
            int t = neutral;
            for (int v : own) t += v;
            return t;
        }
    }

    record Placed(String card, int owner, String nation, int era) {}

    record Person(String card, int owner) {}

    public final int playerCount;
    public final String[] names;
    private final Random rng;
    private final Map<String, Cell[]> cells = new LinkedHashMap<>();
    private final List<Agent> agents = new ArrayList<>();
    private final int[] extras, gold;
    private final List<List<String>> hands = new ArrayList<>(), goals = new ArrayList<>();
    private final List<Placed> placed = new ArrayList<>();
    private final List<Person> persons = new ArrayList<>();
    private final Deque<String> eventDeck = new ArrayDeque<>(), locationDeck = new ArrayDeque<>(), playerDeck = new ArrayDeque<>();
    private final Deque<Integer> eraDeck = new ArrayDeque<>();
    private final List<String> log = new ArrayList<>();
    private int nextAgent = 1;

    public int round = 1, current;
    public Phase phase = Phase.TURN;
    public String winnerText;
    private int[] winners = new int[0];
    private String drawEvent, drawNation;
    private int drawEra = -1;

    public Game(List<String> playerNames, long seed) {
        if (playerNames.size() < 2 || playerNames.size() > 4) throw new TimewarException("Timewar is played by 2 to 4 players.");
        playerCount = playerNames.size();
        names = playerNames.toArray(new String[0]);
        rng = new Random(seed);
        extras = new int[playerCount];
        gold = new int[playerCount];
        for (Data.Nation n : Data.NATIONS.values()) {
            Cell[] row = new Cell[3];
            for (int e = 0; e < 3; e++) row[e] = new Cell(n.power()[e], playerCount);
            cells.put(n.id(), row);
        }
        List<String> pc = new ArrayList<>(Data.PLAYER_CARDS.stream().map(Card::id).toList());
        Collections.shuffle(pc, rng);
        playerDeck.addAll(pc);
        List<String> gs = new ArrayList<>(Data.GOALS.stream().map(Goal::id).toList());
        Collections.shuffle(gs, rng);
        for (int p = 0; p < playerCount; p++) {
            gold[p] = START_GOLD;
            for (int e = 0; e < 3; e++) agents.add(new Agent(nextAgent++, p, e));
            hands.add(new ArrayList<>());
            goals.add(new ArrayList<>(gs.subList(p * 3, p * 3 + 3)));
            draw(p);
            draw(p);
        }
        log("The timeline is open. " + names[0] + " begins.");
        beginTurn();
    }

    // ------------------------------------------------------------------------------------------------ board

    private Cell cell(String nation, int era) {
        return cells.get(nation)[era];
    }

    private boolean has(String person) {
        return persons.stream().anyMatch(p -> p.card.equals(person));
    }

    private Person person(String card) {
        return persons.stream().filter(p -> p.card.equals(card)).findFirst().orElse(null);
    }

    private Placed placedAt(String card, String nation, int era) {
        return placed.stream().filter(p -> p.card.equals(card) && p.nation.equals(nation) && p.era == era).findFirst().orElse(null);
    }

    /** The nations next to a battlefield, in its era (the map's borders, changed by Genghis Khan and Columbus). */
    public Set<String> adjacent(String nation, int era) {
        Set<String> s = new LinkedHashSet<>(Data.NATIONS.get(nation).adjacent().get(era));
        if (has("columbus")) {
            if (nation.equals("america")) s.remove("england");
            if (nation.equals("england")) s.remove("america");
            if (nation.equals("aztec")) s.add("india");
            if (nation.equals("india")) s.add("aztec");
        }
        if (has("genghis")) {
            Set<String> west = Set.of("america", "aztec", "maya");
            if (nation.equals("mongolian")) {
                for (String n : Data.NATIONS.keySet()) if (!west.contains(n) && !n.equals(nation)) s.add(n);
            } else if (!west.contains(nation)) {
                s.add("mongolian");
            }
        }
        return s;
    }

    private int addOwn(String nation, int era, int seat, int k) {
        Cell c = cell(nation, era);
        Placed holy = placedAt("holy_place", nation, era);
        int added = 0;
        for (int i = 0; i < k; i++) {
            if (c.total() >= CAP) break;
            if (holy != null && holy.owner != seat && c.own[seat] >= 3) break;
            c.own[seat]++;
            added++;
        }
        return added;
    }

    /** Removes power of {@code who} (-1 = the neutral power); a Trade Centre keeps the battlefield at 3 power at least. */
    private int removePower(String nation, int era, int who, int k) {
        Cell c = cell(nation, era);
        boolean floor = placedAt("trade_centre", nation, era) != null;
        int removed = 0;
        for (int i = 0; i < k; i++) {
            if (floor && c.total() <= 3) break;
            if (who < 0) {
                if (c.neutral <= 0) break;
                c.neutral--;
            } else {
                if (c.own[who] <= 0) break;
                c.own[who]--;
            }
            removed++;
        }
        return removed;
    }

    private int strongest(Cell c) {
        int best = -1, bestV = 0;
        List<Integer> seats = new ArrayList<>();
        for (int i = 0; i < playerCount; i++) seats.add(i);
        Collections.shuffle(seats, rng);
        for (int i : seats) if (c.own[i] > bestV) {
            bestV = c.own[i];
            best = i;
        }
        return best;
    }

    private List<Agent> agentsAt(String nation, int era) {
        return agents.stream().filter(a -> nation.equals(a.at) && a.era == era).toList();
    }

    private boolean hasAgentAt(int seat, String nation, int era) {
        return agents.stream().anyMatch(a -> a.owner == seat && nation.equals(a.at) && a.era == era);
    }

    // ------------------------------------------------------------------------------------------------ scoring

    public int points(int seat) {
        int n = 0;
        for (Cell[] row : cells.values()) for (Cell c : row) if (c.own[seat] >= 5) n++;
        return n;
    }

    public boolean goalDone(int seat, String goal) {
        switch (goal) {
            case "time_lord" -> {
                for (int e = 0; e < 3; e++) {
                    boolean any = false;
                    for (Cell[] row : cells.values()) any |= row[e].own[seat] >= 3;
                    if (!any) return false;
                }
                return true;
            }
            case "rome_forever" -> {
                for (int e = 0; e < 3; e++) if (cell("rome", e).own[seat] <= 0) return false;
                return true;
            }
            case "three_continents" -> {
                Set<String> cs = new LinkedHashSet<>();
                for (Data.Nation n : Data.NATIONS.values()) for (Cell c : cells.get(n.id())) if (c.own[seat] > 0) cs.add(n.continent());
                return cs.size() >= 3;
            }
            case "hoard" -> {
                return gold[seat] >= 10;
            }
            case "dominion" -> {
                for (Cell[] row : cells.values()) {
                    int k = 0;
                    for (Cell c : row) if (c.own[seat] >= 5) k++;
                    if (k >= 2) return true;
                }
                return false;
            }
            case "army" -> {
                return agents.stream().filter(a -> a.owner == seat).count() >= 8;
            }
            case "full_house" -> {
                for (Cell[] row : cells.values()) for (Cell c : row) if (c.own[seat] >= 6) return true;
                return false;
            }
            case "spread" -> {
                Set<String> at = new LinkedHashSet<>();
                for (Agent a : agents) if (a.owner == seat && a.at != null) at.add(a.at + a.era);
                return at.size() >= 6;
            }
            case "far_east" -> {
                return controlled(seat, "Asian", -1, 5) >= 2;
            }
            case "old_world" -> {
                return controlled(seat, "European", -1, 3) >= 3;
            }
            case "conqueror" -> {
                for (Data.Nation n : Data.NATIONS.values()) for (int e = 0; e < 3; e++)
                    if (n.power()[e] >= 4 && cell(n.id(), e).own[seat] >= 5) return true;
                return false;
            }
            case "modern_age" -> {
                return controlled(seat, null, 2, 5) >= 2;
            }
            default -> {
                return false;
            }
        }
    }

    /** Battlefields (of a continent and/or an era, when given) where the seat holds at least {@code min} power. */
    private int controlled(int seat, String continent, int era, int min) {
        int k = 0;
        for (Data.Nation n : Data.NATIONS.values()) {
            if (continent != null && !n.continent().equals(continent)) continue;
            for (int e = 0; e < 3; e++) if ((era < 0 || e == era) && cell(n.id(), e).own[seat] >= min) k++;
        }
        return k;
    }

    public int goalsDone(int seat) {
        return (int) goals.get(seat).stream().filter(g -> goalDone(seat, g)).count();
    }

    // ------------------------------------------------------------------------------------------------ rounds

    private void draw(int seat) {
        if (playerDeck.isEmpty()) return;
        hands.get(seat).add(playerDeck.poll());
        while (hands.get(seat).size() > HAND_LIMIT) {
            String dropped = hands.get(seat).remove(0);
            log(names[seat] + " discards " + card(dropped).name() + " (hand limit).");
        }
    }

    private static Card card(String id) {
        return Data.PLAYER_CARDS.stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    private void beginTurn() {
        int p = current;
        int income = (int) agents.stream().filter(a -> a.owner == p && a.at != null).count();
        gold[p] += income;
        for (Agent a : agents) if (a.owner == p) a.acted = false;
        draw(p);
        log("— Round " + round + ": " + names[p] + " (" + income + " gold from agents in play) —");
        if (eventDeck.isEmpty()) {
            List<String> l = new ArrayList<>(Data.EVENTS.stream().map(Card::id).toList());
            Collections.shuffle(l, rng);
            eventDeck.addAll(l);
        }
        if (locationDeck.isEmpty()) {
            List<String> l = new ArrayList<>(Data.NATIONS.keySet());
            Collections.shuffle(l, rng);
            locationDeck.addAll(l);
        }
        if (eraDeck.isEmpty()) {
            List<Integer> l = new ArrayList<>(List.of(0, 1, 2));
            Collections.shuffle(l, rng);
            eraDeck.addAll(l);
        }
        drawEvent = eventDeck.poll();
        drawNation = locationDeck.poll();
        drawEra = eraDeck.poll();
        Card ev = Data.EVENTS.stream().filter(c -> c.id().equals(drawEvent)).findFirst().orElseThrow();
        log("World event: " + ev.name() + " at " + Data.NATIONS.get(drawNation).name() + " (" + Data.ERAS[drawEra] + ").");
        resolve(drawEvent, drawNation, drawEra, p);
    }

    private void resolve(String id, String n, int e, int actor) {
        Cell c = cell(n, e);
        String where = Data.NATIONS.get(n).name() + " (" + Data.ERAS[e] + ")";
        switch (id) {
            case "time_shift" -> {
                int moved = 0;
                for (Agent a : agents) {
                    if (moved >= 2) break;
                    if (a.owner == actor && n.equals(a.at)) {
                        a.era = (a.era + 1) % 3;
                        moved++;
                    }
                }
                if (moved > 0) log(names[actor] + "'s agents (" + moved + ") shift to the next era in " + Data.NATIONS.get(n).name() + ".");
            }
            case "strategic_retreat" -> {
                List<String> adj = new ArrayList<>(adjacent(n, e));
                if (!adj.isEmpty()) for (Agent a : agentsAt(n, e)) a.at = adj.get(rng.nextInt(adj.size()));
            }
            case "brilliant_strategy" -> {
                Agent a = agents.stream().filter(x -> x.owner == actor && x.at == null && x.era == e).findFirst().orElse(null);
                if (a != null) {
                    a.at = n;
                    log(names[actor] + " places a free agent at " + where + ".");
                }
            }
            case "clash_of_titans" -> {
                List<Integer> top = new ArrayList<>();
                for (int i = 0; i < playerCount; i++) if (c.own[i] > 0) top.add(i);
                Collections.shuffle(top, rng);
                top.sort((x, y) -> c.own[y] - c.own[x]);
                if (top.size() >= 2) {
                    int a = top.get(0), b = top.get(1), ra = rng.nextInt(6) + 1, rb = rng.nextInt(6) + 1;
                    if (ra != rb) {
                        int win = ra > rb ? a : b, lose = ra > rb ? b : a;
                        removePower(n, e, lose, 1);
                        addOwn(n, e, win, 1);
                        log("Clash of Titans: " + names[win] + " beats " + names[lose] + " (" + Math.max(ra, rb) + " to " + Math.min(ra, rb) + ").");
                    }
                }
            }
            case "assassination" -> {
                List<Agent> rivals = agentsAt(n, e).stream().filter(a -> a.owner != actor).toList();
                if (!rivals.isEmpty()) {
                    Agent a = rivals.get(rng.nextInt(rivals.size()));
                    a.at = null;
                    log("An agent of " + names[a.owner] + " is struck down at " + where + " and returns to the reserve.");
                }
            }
            case "war" -> {
                List<String> adj = new ArrayList<>(adjacent(n, e));
                war(n, e);
                if (!adj.isEmpty()) war(adj.get(rng.nextInt(adj.size())), e);
            }
            case "exploration" -> {
                List<String> adj = new ArrayList<>(adjacent(n, e));
                int moved = 0;
                if (!adj.isEmpty()) for (Agent a : agentsAt(n, e)) {
                    if (a.owner == actor && moved < 2) {
                        a.at = adj.get(rng.nextInt(adj.size()));
                        moved++;
                    }
                }
            }
            case "reset" -> {
                Placed p = placed.stream().filter(x -> x.nation.equals(n) && x.era == e).findFirst().orElse(null);
                if (p != null) {
                    placed.remove(p);
                    log(card(p.card).name() + " at " + where + " is removed.");
                } else {
                    int s = strongest(c);
                    if (s >= 0) removePower(n, e, s, 1);
                }
            }
            case "plague" -> {
                for (int i = 0; i < 2; i++) {
                    int s = strongest(c);
                    if (s >= 0) removePower(n, e, s, 1);
                    else removePower(n, e, -1, 1);
                }
            }
            case "golden_age" -> {
                if (c.total() < CAP) c.neutral++;
            }
            case "rebellion" -> {
                for (int i = 0; i < playerCount; i++) removePower(n, e, i, 1);
            }
            case "trade_boom" -> {
                for (int i = 0; i < playerCount; i++) if (hasAgentAt(i, n, e)) gold[i] += 2;
            }
            case "famine" -> {
                for (Agent a : agentsAt(n, e)) {
                    if (gold[a.owner] > 0) gold[a.owner]--;
                    else removePower(n, e, a.owner, 1);
                }
            }
            case "migration" -> {
                List<String> adj = adjacent(n, e).stream().filter(x -> cell(x, e).total() < CAP).toList();
                if (c.neutral > 0 && !adj.isEmpty() && removePower(n, e, -1, 1) > 0) cell(adj.get(rng.nextInt(adj.size())), e).neutral++;
            }
            case "revolution" -> {
                for (int i = 0; i < playerCount; i++) removePower(n, e, i, c.own[i] / 2);
            }
            case "treasure" -> gold[actor] += 3;
            case "conscription" -> {
                for (int i = 0; i < playerCount; i++) if (hasAgentAt(i, n, e)) addOwn(n, e, i, 1);
            }
            case "siege" -> {
                int s = strongest(c);
                if (s >= 0) removePower(n, e, s, 2);
            }
            case "alliance" -> {
                if (hasAgentAt(actor, n, e)) addOwn(n, e, actor, 1);
                List<String> adj = adjacent(n, e).stream().filter(x -> hasAgentAt(actor, x, e)).toList();
                if (!adj.isEmpty()) addOwn(adj.get(rng.nextInt(adj.size())), e, actor, 1);
            }
            case "prophecy" -> {
                draw(actor);
                draw(actor);
            }
            case "barbarians" -> {
                for (int i = 0; i < 2 && c.total() < CAP; i++) c.neutral++;
            }
            case "pandemic" -> {
                for (String x : concat(n, adjacent(n, e))) for (int i = 0; i < playerCount; i++) removePower(x, e, i, 1);
            }
            case "renaissance" -> {
                for (int k = 0; k < 3; k++) if (hasAgentAt(actor, n, k)) addOwn(n, k, actor, 1);
            }
            case "time_rift" -> {
                int k = (e + 1 + rng.nextInt(2)) % 3;
                Cell o = cell(n, k);
                int t = o.neutral;
                o.neutral = c.neutral;
                c.neutral = t;
            }
            default -> throw new IllegalStateException("Unknown event " + id);
        }
    }

    private static List<String> concat(String first, Set<String> rest) {
        List<String> l = new ArrayList<>();
        l.add(first);
        l.addAll(rest);
        return l;
    }

    private void war(String n, int e) {
        Cell c = cell(n, e);
        List<Integer> in = new ArrayList<>();
        for (int i = 0; i < playerCount; i++) if (c.own[i] > 0) in.add(i);
        if (in.size() < 2) return;
        Map<Integer, Integer> score = new LinkedHashMap<>();
        int best = -1;
        for (int i : in) {
            int v = rng.nextInt(6) + 1 + c.own[i];
            score.put(i, v);
            best = Math.max(best, v);
        }
        StringBuilder sb = new StringBuilder("War at " + Data.NATIONS.get(n).name() + " (" + Data.ERAS[e] + "): ");
        for (int i : in) {
            sb.append(names[i]).append(' ').append(score.get(i)).append("  ");
            if (score.get(i) < best) removePower(n, e, i, 1);
        }
        log(sb.toString().trim());
    }

    // ------------------------------------------------------------------------------------------------ actions

    private void turnOf(int seat) {
        if (phase != Phase.TURN) throw new TimewarException("The game is over.");
        if (seat != current) throw new TimewarException("It is not your turn.");
    }

    private static int i(Map<String, Object> a, String k, int d) {
        Object v = a.get(k);
        if (v instanceof Number n) return n.intValue();
        if (v instanceof String s) try { return Integer.parseInt(s); } catch (NumberFormatException e) { return d; }
        return d;
    }

    private static String s(Map<String, Object> a, String k) {
        Object v = a.get(k);
        return v == null ? null : String.valueOf(v);
    }

    private String nationArg(Map<String, Object> a, String k) {
        String n = s(a, k);
        if (n == null || !Data.NATIONS.containsKey(n)) throw new TimewarException("Choose a nation.");
        return n;
    }

    private int eraArg(Map<String, Object> a, String k) {
        int e = i(a, k, -1);
        if (e < 0 || e > 2) throw new TimewarException("Choose an era.");
        return e;
    }

    private Agent own(int seat, Map<String, Object> a) {
        int id = i(a, "agent", -1);
        Agent g = agents.stream().filter(x -> x.id == id && x.owner == seat).findFirst().orElse(null);
        if (g == null) throw new TimewarException("That is not your agent.");
        return g;
    }

    public synchronized void act(int seat, Map<String, Object> a) {
        turnOf(seat);
        String type = s(a, "type");
        if (type == null) throw new TimewarException("What do you want to do?");
        switch (type) {
            case "place" -> {
                int era = eraArg(a, "era");
                String n = nationArg(a, "nation");
                Agent g = agents.stream().filter(x -> x.owner == seat && x.at == null && x.era == era).findFirst()
                        .orElseThrow(() -> new TimewarException("You have no " + Data.ERAS[era] + " agent in reserve."));
                g.at = n;
                g.acted = true;
                log(names[seat] + " places an agent in " + Data.NATIONS.get(n).name() + " (" + Data.ERAS[era] + ").");
            }
            case "move" -> {
                Agent g = own(seat, a);
                String to = nationArg(a, "nation");
                if (g.at == null) throw new TimewarException("That agent is in the reserve: place it first.");
                if (g.acted) throw new TimewarException("That agent has already acted this turn.");
                if (!adjacent(g.at, g.era).contains(to)) throw new TimewarException(Data.NATIONS.get(to).name() + " does not border " + Data.NATIONS.get(g.at).name() + " in the " + Data.ERAS[g.era] + " era.");
                g.at = to;
                g.acted = true;
                log(names[seat] + " moves an agent to " + Data.NATIONS.get(to).name() + " (" + Data.ERAS[g.era] + ").");
            }
            case "gather" -> {
                Agent g = own(seat, a);
                ready(g);
                if (addOwn(g.at, g.era, seat, 1) == 0) throw new TimewarException("No power can be gathered there (the battlefield is full, or a Holy Place stops it).");
                g.acted = true;
            }
            case "remove" -> {
                Agent g = own(seat, a);
                ready(g);
                String who = s(a, "target");
                int w = "neutral".equals(who) ? -1 : i(a, "target", -2);
                if (w == seat || w < -1 || w >= playerCount) throw new TimewarException("Choose whose power to remove.");
                int k = g.at.equals("rome") && has("caesar") && person("caesar").owner == seat ? 2 : 1;
                if (removePower(g.at, g.era, w, k) == 0) throw new TimewarException("There is no power there to remove (or a Trade Centre protects it).");
                g.acted = true;
                log(names[seat] + " removes power of " + (w < 0 ? "the nation" : names[w]) + " at " + Data.NATIONS.get(g.at).name() + " (" + Data.ERAS[g.era] + ").");
            }
            case "buy" -> {
                int era = eraArg(a, "era");
                int cost = buyCost(seat);
                if (extras[seat] >= MAX_EXTRA_AGENTS) throw new TimewarException("You cannot have more agents.");
                if (gold[seat] < cost) throw new TimewarException("An agent costs " + cost + " gold.");
                gold[seat] -= cost;
                extras[seat]++;
                agents.add(new Agent(nextAgent++, seat, era));
                log(names[seat] + " buys an agent (" + Data.ERAS[era] + ").");
            }
            case "play" -> play(seat, a);
            case "end" -> endTurn();
            default -> throw new TimewarException("Unknown action " + type + ".");
        }
        if (phase == Phase.TURN) {
            // nothing else: the turn goes on until the player ends it
        }
    }

    private void ready(Agent g) {
        if (g.at == null) throw new TimewarException("That agent is in the reserve: place it first.");
        if (g.acted) throw new TimewarException("That agent has already acted this turn.");
    }

    /** Whether one more power of {@code seat} fits on the battlefield (not full, no Holy Place in the way). */
    public synchronized boolean canGather(String nation, int era, int seat) {
        Cell c = cell(nation, era);
        Placed holy = placedAt("holy_place", nation, era);
        return c.total() < CAP && !(holy != null && holy.owner != seat && c.own[seat] >= 3);
    }

    /** Whether power of {@code who} (-1 = the nation) can be removed there (a Trade Centre keeps 3 power in place). */
    public synchronized boolean canRemove(String nation, int era, int who) {
        Cell c = cell(nation, era);
        if (placedAt("trade_centre", nation, era) != null && c.total() <= 3) return false;
        return who < 0 ? c.neutral > 0 : c.own[who] > 0;
    }

    public synchronized boolean hasPlaceCard(String nation, int era) {
        return placed.stream().anyMatch(p -> p.nation.equals(nation) && p.era == era);
    }

    public int buyCost(int seat) {
        if (extras[seat] >= MAX_EXTRA_AGENTS) return 0;
        int cost = Data.AGENT_COST[extras[seat]];
        Person mp = person("marco_polo");
        if (mp != null && mp.owner == seat && (agents.stream().anyMatch(a -> a.owner == seat && ("china".equals(a.at) || "england".equals(a.at))))) cost = Math.max(1, cost - 1);
        return cost;
    }

    private void play(int seat, Map<String, Object> a) {
        String id = s(a, "card");
        if (id == null || !hands.get(seat).contains(id)) throw new TimewarException("That card is not in your hand.");
        Card c = card(id);
        if (gold[seat] < c.cost()) throw new TimewarException(c.name() + " costs " + c.cost() + " gold.");
        switch (id) {
            case "senate" -> cell("rome", 0).neutral = Math.min(CAP, cell("rome", 0).neutral + 1);
            case "timeline" -> {
                String n = nationArg(a, "nation");
                for (int e = 1; e < 3; e++) if (cell(n, e).total() < CAP) cell(n, e).neutral++;
            }
            case "trade_centre", "holy_place" -> {
                String n = nationArg(a, "nation");
                int e = eraArg(a, "era");
                if (placed.stream().anyMatch(p -> p.nation.equals(n) && p.era == e)) throw new TimewarException("There is already a place card on that battlefield.");
                placed.add(new Placed(id, seat, n, e));
            }
            case "richard" -> cell("arabian", 1).neutral = Math.max(0, cell("arabian", 1).neutral - 2);
            case "saladin" -> {
                for (int e = 0; e < 3; e++) if (cell("arabian", e).total() < CAP) cell("arabian", e).neutral++;
            }
            default -> {
                if (has(id)) throw new TimewarException(c.name() + " is already in play.");
                persons.add(new Person(id, seat));
            }
        }
        gold[seat] -= c.cost();
        hands.get(seat).remove(id);
        log(names[seat] + " plays " + c.name() + ".");
    }

    private void endTurn() {
        current++;
        if (current >= playerCount) {
            current = 0;
            if (checkWin()) return;
            round++;
        }
        beginTurn();
    }

    private boolean checkWin() {
        List<Integer> ok = new ArrayList<>();
        for (int p = 0; p < playerCount; p++) if (points(p) >= TARGET_POINTS && goalsDone(p) >= 2) ok.add(p);
        boolean timeUp = round >= MAX_ROUNDS;
        if (ok.isEmpty() && !timeUp) return false;
        List<Integer> pool = ok.isEmpty() ? new ArrayList<>(java.util.stream.IntStream.range(0, playerCount).boxed().toList()) : ok;
        pool.sort((x, y) -> {
            int d = points(y) - points(x);
            if (d == 0) d = goalsDone(y) - goalsDone(x);
            if (d == 0) d = gold[y] - gold[x];
            return d;
        });
        int w = pool.get(0);
        winners = new int[]{w};
        phase = Phase.FINISHED;
        winnerText = ok.isEmpty()
                ? names[w] + " holds the most of the timeline after " + MAX_ROUNDS + " rounds (" + points(w) + " points)."
                : names[w] + " wins with " + points(w) + " points and " + goalsDone(w) + " of 3 secret goals.";
        log(winnerText);
        return true;
    }

    private void log(String s) {
        log.add(s);
        if (log.size() > 400) log.remove(0);
    }

    // ------------------------------------------------------------------------------------------------ views

    /** The state as one seat may see it (their own hand and goals; the others' only once the game is over). */
    public synchronized Map<String, Object> view(int seat) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("round", round);
        m.put("maxRounds", MAX_ROUNDS);
        m.put("targetPoints", TARGET_POINTS);
        m.put("current", current);
        m.put("phase", phase.name());
        m.put("winner", winnerText);
        m.put("winners", winners);
        List<Map<String, Object>> ps = new ArrayList<>();
        for (int p = 0; p < playerCount; p++) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("name", names[p]);
            o.put("gold", gold[p]);
            o.put("points", points(p));
            final int pl = p;
            o.put("agents", agents.stream().filter(a -> a.owner == pl).count());
            int[] reserve = new int[3];
            for (Agent a : agents) if (a.owner == p && a.at == null) reserve[a.era]++;
            o.put("reserve", reserve);
            o.put("hand", hands.get(p).size());
            o.put("buyCost", buyCost(p));
            if (p == seat || phase == Phase.FINISHED) o.put("goalsDone", goalsDone(p));
            ps.add(o);
        }
        m.put("players", ps);
        Map<String, Object> cs = new LinkedHashMap<>();
        for (Map.Entry<String, Cell[]> e : cells.entrySet()) {
            List<Map<String, Object>> row = new ArrayList<>();
            for (int era = 0; era < 3; era++) {
                Cell c = e.getValue()[era];
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("neutral", c.neutral);
                o.put("own", c.own);
                o.put("adjacent", adjacent(e.getKey(), era));
                row.add(o);
            }
            cs.put(e.getKey(), row);
        }
        m.put("cells", cs);
        List<Map<String, Object>> ag = new ArrayList<>();
        for (Agent a : agents) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", a.id);
            o.put("owner", a.owner);
            o.put("era", a.era);
            o.put("at", a.at);
            o.put("acted", a.acted);
            ag.add(o);
        }
        m.put("agents", ag);
        m.put("places", placed.stream().map(p -> Map.of("card", p.card, "owner", p.owner, "nation", p.nation, "era", p.era)).toList());
        m.put("persons", persons.stream().map(p -> Map.of("card", p.card, "owner", p.owner)).toList());
        if (drawEvent != null) m.put("draw", Map.of("event", drawEvent, "nation", drawNation, "era", drawEra));
        m.put("log", List.copyOf(log.subList(Math.max(0, log.size() - 60), log.size())));
        if (seat >= 0 && seat < playerCount) {
            Map<String, Object> me = new LinkedHashMap<>();
            me.put("seat", seat);
            me.put("hand", List.copyOf(hands.get(seat)));
            List<Map<String, Object>> gl = new ArrayList<>();
            for (String g : goals.get(seat)) gl.add(Map.of("id", g, "done", goalDone(seat, g)));
            me.put("goals", gl);
            m.put("me", me);
        }
        if (phase == Phase.FINISHED) {
            List<List<String>> all = new ArrayList<>();
            for (int p = 0; p < playerCount; p++) all.add(List.copyOf(goals.get(p)));
            m.put("allGoals", all);
        }
        return m;
    }

    /** Static card texts for the browser. */
    public static Map<String, Object> catalogue() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("eras", Data.ERAS);
        m.put("nations", Data.NATIONS.values());
        m.put("events", Data.EVENTS);
        m.put("cards", Data.PLAYER_CARDS);
        m.put("goals", Data.GOALS);
        m.put("agentCosts", Data.AGENT_COST);
        return m;
    }

    // ---- hooks for tests

    /** Test hook: put power on a battlefield. */
    public synchronized void debugSet(String nation, int era, int seat, int power) {
        cell(nation, era).own[seat] = power;
    }

    public synchronized int debugPower(String nation, int era, int seat) {
        return cell(nation, era).own[seat];
    }

    public synchronized int debugNeutral(String nation, int era) {
        return cell(nation, era).neutral;
    }

    public synchronized void debugGold(int seat, int g) {
        gold[seat] = g;
    }

    public synchronized int gold(int seat) {
        return gold[seat];
    }

    public synchronized List<Agent> agents() {
        return List.copyOf(agents);
    }

    public synchronized List<String> hand(int seat) {
        return List.copyOf(hands.get(seat));
    }

    public synchronized void debugResolve(String event, String nation, int era, int actor) {
        resolve(event, nation, era, actor);
    }

    public synchronized void debugGiveCard(int seat, String card) {
        hands.get(seat).add(card);
    }
}
