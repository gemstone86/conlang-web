package com.timewar.web;

import static org.junit.jupiter.api.Assertions.*;

import com.timewar.core.TimewarException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RoomTest {
    private static Room room() {
        return new Room("TEST1", Object::toString);
    }

    @Test
    void aRoomTakesFourPlayersAndGivesDuplicateNamesANumber() {
        Room r = room();
        r.join("Ada");
        r.join("Ada");
        r.join("Bo");
        r.join("Cy");
        assertThrows(TimewarException.class, () -> r.join("Di"));
        assertEquals("Ada 2", ((Map<?, ?>) ((java.util.List<?>) r.summary().get("players")).get(1)).get("name"));
    }

    @Test
    void onlyTheHostStartsAndNeedsTwoPlayers() {
        Room r = room();
        Room.Seat a = r.join("Ada");
        assertThrows(TimewarException.class, () -> r.handle(0, Map.of("type", "start")));
        r.join("Bo");
        assertThrows(TimewarException.class, () -> r.handle(1, Map.of("type", "start")));
        r.handle(0, Map.of("type", "start"));
        assertTrue((Boolean) r.summary().get("started"));
        assertThrows(TimewarException.class, () -> r.join("Cy"), "a started room is closed");
        assertEquals(0, r.seatOf(a.token));
    }

    @Test
    void aPlayerWhoHasGoneAwayLosesTheirTurnAfterTheGracePeriod() {
        Room r = room();
        r.join("Ada");
        r.join("Bo");
        r.handle(0, Map.of("type", "start"));
        long later = System.currentTimeMillis() + 120_000;
        r.tick(later, 60_000);                       // nobody is connected: whoever's turn it is is passed
        r.tick(later, 60_000);
        assertFalse(r.finished());
    }

    @Test
    void theHostCanAddABotAndPlayAlone() {
        Room r = room();
        r.join("Ada");
        r.handle(0, Map.of("type", "addBot"));
        assertEquals(2, ((java.util.List<?>) r.summary().get("players")).size());
        r.handle(0, Map.of("type", "start"));
        assertTrue((Boolean) r.summary().get("started"));
    }
}
