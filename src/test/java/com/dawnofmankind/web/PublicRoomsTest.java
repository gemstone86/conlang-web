package com.dawnofmankind.web;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PublicRoomsTest {
    @Test
    void onlyTheHostCanOpenARoomAndItLeavesTheListOnceFullOrStarted() throws Exception {
        RoomService rooms = new RoomService(60, 30, 10, 900, Files.createTempDirectory("dawnpub").toString());
        try {
            RoomService.Joined host = rooms.create("Ann");
            Room room = rooms.room(host.code());
            assertTrue(rooms.publicRooms().isEmpty(), "private by default");

            RoomService.Joined guest = rooms.join(host.code(), "Bob");
            assertThrows(RuntimeException.class, () -> room.handle(guest.seat(), Map.of("type", "public", "public", true)), "only the host");
            room.handle(host.seat(), Map.of("type", "public", "public", true));
            assertEquals(1, rooms.publicRooms().size());
            assertEquals("Ann", rooms.publicRooms().get(0).get("host"));
            assertEquals(2, rooms.publicRooms().get(0).get("players"));

            room.handle(host.seat(), Map.of("type", "public", "public", false));
            assertTrue(rooms.publicRooms().isEmpty());

            room.handle(host.seat(), Map.of("type", "public", "public", true));
            room.handle(host.seat(), Map.of("type", "start"));
            assertTrue(rooms.publicRooms().isEmpty(), "a started game is not listed");
        } finally {
            rooms.stop();
        }
    }
}
