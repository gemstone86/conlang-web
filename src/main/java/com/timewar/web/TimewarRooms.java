package com.timewar.web;

import com.timewar.core.TimewarException;
import jakarta.annotation.PreDestroy;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** All Timewar rooms, in memory. A restart ends every game. */
@Service
public class TimewarRooms {
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    private final JsonMapper json = JsonMapper.builder().build();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "timewar-rooms");
        t.setDaemon(true);
        return t;
    });
    private final long graceMillis, idleMillis, finishedMillis, botDelayMillis;

    public TimewarRooms(@Value("${timewar.away-grace-seconds:60}") long graceSeconds,
                        @Value("${timewar.idle-room-minutes:60}") long idleMinutes,
                        @Value("${timewar.finished-room-minutes:15}") long finishedMinutes,
                        @Value("${timewar.bot-move-millis:700}") long botMoveMillis) {
        botDelayMillis = botMoveMillis;
        graceMillis = graceSeconds * 1000;
        idleMillis = idleMinutes * 60_000;
        finishedMillis = finishedMinutes * 60_000;
        timer.scheduleWithFixedDelay(this::tick, 5, 5, TimeUnit.SECONDS);
    }

    public record Joined(String code, String token, int seat) {}

    public Joined create(String name) {
        if (rooms.size() > 1000) throw new TimewarException("Too many rooms are open right now. Try again later.");
        String code;
        Room room;
        do {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 5; i++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            code = sb.toString();
            room = new Room(code, json::writeValueAsString, timer, botDelayMillis);
        } while (rooms.putIfAbsent(code, room) != null);
        Room.Seat s = room.join(name);
        return new Joined(code, s.token, 0);
    }

    public Joined join(String code, String name) {
        Room r = room(code);
        Room.Seat s = r.join(name);
        return new Joined(r.code, s.token, r.seatOf(s.token));
    }

    public Room room(String code) {
        Room r = find(code);
        if (r == null) throw new TimewarException("No room with code " + code + ".");
        return r;
    }

    public Room find(String code) {
        return code == null ? null : rooms.get(code.trim().toUpperCase());
    }

    JsonMapper json() {
        return json;
    }

    void tick() {
        long now = System.currentTimeMillis();
        for (Room r : rooms.values()) {
            try {
                r.tick(now, graceMillis);
                if (r.idleSince(now - (r.finished() ? finishedMillis : idleMillis))) rooms.remove(r.code);
            } catch (RuntimeException e) {
                // one broken room must not stop the others
            }
        }
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }
}
