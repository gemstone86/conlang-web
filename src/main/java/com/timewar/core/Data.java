package com.timewar.core;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;

/** The fixed content of Timewar: the board (from board.json) and the cards. All cards are drafts to be tuned in play. */
public final class Data {
    public static final String[] ERAS = {"Ancient", "Medieval", "Modern"};

    public record Nation(String id, String name, String continent, int[] power, List<List<String>> adjacent) {}

    public record Card(String id, String name, String type, int cost, String text) {}

    public record Goal(String id, String name, String text) {}

    public static final Map<String, Nation> NATIONS = new LinkedHashMap<>();

    static {
        try (InputStream in = Data.class.getResourceAsStream("/timewar/board.json")) {
            Map<?, ?> root = new Yaml().load(in);                       // JSON is valid YAML
            for (Object o : (List<?>) root.get("nations")) {
                Map<?, ?> m = (Map<?, ?>) o;
                List<?> p = (List<?>) m.get("power");
                int[] power = {(Integer) p.get(0), (Integer) p.get(1), (Integer) p.get(2)};
                List<List<String>> adj = new ArrayList<>();
                for (Object era : (List<?>) m.get("adjacent")) {
                    List<String> l = new ArrayList<>();
                    for (Object x : (List<?>) era) l.add(String.valueOf(x));
                    adj.add(l);
                }
                String id = String.valueOf(m.get("id"));
                NATIONS.put(id, new Nation(id, String.valueOf(m.get("name")), String.valueOf(m.get("continent")), power, adj));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the Timewar board", e);
        }
    }

    private static Card ev(String id, String name, String text) {
        return new Card(id, name, "event", 0, text);
    }

    /**
     * World events: each round one is drawn with a location and an era; it happens on that battlefield (the location in
     * that era), and the player whose turn it is is the "active player".
     */
    public static final List<Card> EVENTS = List.of(
            ev("time_shift", "Time Shift", "The active player's agents on the target location (up to two) step into the next era."),
            ev("strategic_retreat", "Strategic Retreat", "Every agent on the target battlefield moves to an adjacent battlefield in the same era."),
            ev("brilliant_strategy", "Brilliant Strategy", "The active player places a free agent on the target battlefield, if one is waiting in reserve."),
            ev("clash_of_titans", "Clash of Titans", "The two players with the most power there roll a die; the winner gains 1 power, the loser loses 1."),
            ev("assassination", "Assassination", "One agent of a rival of the active player on the target battlefield is removed."),
            ev("war", "War", "A war battle on the target and on one adjacent battlefield: every player with power rolls a die + their power; each loser loses 1 power."),
            ev("exploration", "Exploration", "Up to two agents of the active player on the target battlefield move to an adjacent battlefield in the same era."),
            ev("reset", "Reset", "A place card standing on the target battlefield is removed; if there is none, the strongest player there loses 1 power."),
            ev("plague", "Plague", "Everyone loses 2 power on the target battlefield, the strongest first."),
            ev("golden_age", "Golden Age", "The target battlefield gains 1 neutral power."),
            ev("rebellion", "Rebellion", "Every player with power on the target battlefield loses 1."),
            ev("trade_boom", "Trade Boom", "Every player with an agent on the target battlefield gains 2 gold."),
            ev("famine", "Famine", "Every agent on the target battlefield costs its owner 1 gold, or 1 power there if they have none."),
            ev("migration", "Migration", "1 neutral power moves from the target battlefield to an adjacent one."),
            ev("revolution", "Revolution", "Every player's power on the target battlefield is halved (rounded down)."),
            ev("treasure", "Treasure", "The active player gains 3 gold."),
            ev("conscription", "Conscription", "Every player with an agent on the target battlefield gains 1 power there."),
            ev("siege", "Siege", "The strongest player on the target battlefield loses 2 power."),
            ev("alliance", "Alliance", "The active player gains 1 power on the target battlefield and on one adjacent battlefield, if they have an agent there."),
            ev("prophecy", "Prophecy", "The active player draws 2 cards."),
            ev("barbarians", "Barbarians", "The target battlefield gains 2 neutral power."),
            ev("pandemic", "Pandemic", "Everyone loses 1 power on the target battlefield and on every adjacent battlefield."),
            ev("renaissance", "Renaissance", "The active player gains 1 power in every era of the target location where they have an agent."),
            ev("time_rift", "Time Rift", "The neutral power of the target battlefield swaps with that of the same location in another era."));

    private static Card place(String id, String name, String text) {
        return new Card(id, name, "place", 2, text);
    }

    private static Card person(String id, String name, String text) {
        return new Card(id, name, "person", 3, text);
    }

    /** The cards players hold: places (cost 2 gold) and historical persons (cost 3 gold). */
    public static final List<Card> PLAYER_CARDS = List.of(
            place("senate", "The Senate", "Rome in the Ancient era gains 1 neutral power."),
            place("timeline", "Timeline", "Choose a nation: its Medieval and Modern battlefields each gain 1 neutral power."),
            place("trade_centre", "Trade Centre", "Choose a battlefield: its power can never be less than 3."),
            place("holy_place", "Holy Place", "Choose a battlefield: everyone but you can never hold more than 3 power there."),
            person("caesar", "Julius Caesar", "Your agents in Rome remove 2 power instead of 1."),
            person("genghis", "Genghis Khan", "Mongolia borders every nation except America, Aztec and Maya, in all eras."),
            person("richard", "Richard the Lionheart", "Medieval Arabia loses 2 neutral power."),
            person("saladin", "Saladin", "Arabia gains 1 neutral power in every era."),
            person("columbus", "Christopher Columbus", "England no longer borders America in any era; Aztec borders India in all eras."),
            person("marco_polo", "Marco Polo", "You buy agents 1 gold cheaper while at least one of your agents stands in China or England."));

    private static Goal goal(String id, String name, String text) {
        return new Goal(id, name, text);
    }

    /** Secret goals: every player draws 3 and must complete 2 of them (and have enough points) to win. */
    public static final List<Goal> GOALS = List.of(
            goal("time_lord", "Time Lord", "Hold at least 3 power on a battlefield in each of the three eras."),
            goal("rome_forever", "Rome Forever", "Hold power in Rome in every era."),
            goal("three_continents", "Three Continents", "Hold power in a European, an Asian and an American nation."),
            goal("hoard", "Hoard", "Have 10 gold."),
            goal("dominion", "Dominion", "Control (5 power) two battlefields of the same nation."),
            goal("army", "Great Army", "Own 8 agents."),
            goal("full_house", "Full House", "Hold 6 power on one battlefield."),
            goal("spread", "Spread Thin", "Have agents on 6 different battlefields at once."),
            goal("far_east", "The Far East", "Control two Asian battlefields."),
            goal("old_world", "The Old World", "Hold at least 3 power on three European battlefields."),
            goal("conqueror", "Conqueror", "Control a battlefield that began with 4 or more neutral power."),
            goal("modern_age", "Modern Age", "Control two Modern-era battlefields."));

    /** Gold for the n-th extra agent: 1, 2, 2, 2, 3, 3, 4, 5, 5 (the cumulative costs 1, 3, 5, 7, 10, 13, 17, 22, 27). */
    public static final int[] AGENT_COST = {1, 2, 2, 2, 3, 3, 4, 5, 5};

    private Data() {}
}
