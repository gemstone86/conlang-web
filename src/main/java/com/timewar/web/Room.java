package com.timewar.web;

import com.timewar.core.Game;
import com.timewar.core.TimewarException;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Function;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** A Timewar room: up to 4 seats, a lobby, then one game. Methods synchronize on the room. */
public final class Room {
    public static final int MAX_PLAYERS = 4;
    private static final SecureRandom RANDOM = new SecureRandom();

    static final class Seat {
        final String token;
        final String name;
        final Set<WebSocketSession> sessions = new CopyOnWriteArraySet<>();
        long disconnectedAt = System.currentTimeMillis();
        /** A computer player: always connected, moves on its own. */
        boolean bot;

        Seat(String name) {
            byte[] b = new byte[16];
            RANDOM.nextBytes(b);
            token = HexFormat.of().formatHex(b);
            this.name = name;
        }

        boolean connected() {
            return bot || !sessions.isEmpty();
        }
    }

    final String code;
    private final Function<Object, String> json;
    private final List<Seat> seats = new ArrayList<>();
    private Game game;
    private long lastActivity = System.currentTimeMillis();
    private final java.util.concurrent.ScheduledExecutorService timer;
    private final long botDelayMillis;
    private boolean botScheduled;

    Room(String code, Function<Object, String> json) {
        this(code, json, null, 0);
    }

    Room(String code, Function<Object, String> json, java.util.concurrent.ScheduledExecutorService timer, long botDelayMillis) {
        this.code = code;
        this.json = json;
        this.timer = timer;
        this.botDelayMillis = botDelayMillis;
    }

    /** The host adds a computer player in the lobby. */
    private void addBot() {
        if (seats.size() >= MAX_PLAYERS) throw new TimewarException("This room is full (" + MAX_PLAYERS + " players).");
        int n = 1;
        while (taken("Bot " + n)) n++;
        Seat s = new Seat("Bot " + n);
        s.bot = true;
        seats.add(s);
    }

    private void scheduleBot() {
        if (timer == null || botScheduled || game == null || game.phase != Game.Phase.TURN || !seats.get(game.current).bot) return;
        botScheduled = true;
        timer.schedule(() -> {
            synchronized (Room.this) {
                botScheduled = false;
                if (game == null || game.phase != Game.Phase.TURN || !seats.get(game.current).bot) return;
                int seat = game.current;
                try {
                    game.act(seat, com.timewar.core.Bot.next(game, seat));
                } catch (TimewarException e) {
                    game.act(seat, Map.of("type", "end"));          // never get stuck
                }
                broadcast();
            }
        }, botDelayMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    synchronized Seat join(String requestedName) {
        if (game != null) throw new TimewarException("This game has already started.");
        if (seats.size() >= MAX_PLAYERS) throw new TimewarException("This room is full (" + MAX_PLAYERS + " players).");
        String base = clean(requestedName), name = base;
        for (int i = 2; taken(name); i++) name = base + " " + i;
        Seat s = new Seat(name);
        seats.add(s);
        touch();
        broadcast();
        return s;
    }

    private boolean taken(String n) {
        return seats.stream().anyMatch(s -> s.name.equalsIgnoreCase(n));
    }

    static String clean(String n) {
        String s = n == null ? "" : n.replaceAll("[\\p{Cntrl}<>]", "").trim();
        if (s.length() > 24) s = s.substring(0, 24).trim();
        return s.isEmpty() ? "Player" : s;
    }

    synchronized int seatOf(String token) {
        for (int i = 0; i < seats.size(); i++) if (seats.get(i).token.equals(token)) return i;
        return -1;
    }

    synchronized void connect(int seat, WebSocketSession ws) {
        seats.get(seat).sessions.add(ws);
        touch();
        broadcast();
    }

    synchronized void disconnect(WebSocketSession ws) {
        for (Seat s : seats) if (s.sessions.remove(ws)) s.disconnectedAt = System.currentTimeMillis();
        touch();
        broadcast();
    }

    /** A message from the browser: the host starts or leaves; everything else is a move in the game. */
    synchronized void handle(int seat, Map<String, Object> msg) {
        touch();
        String type = String.valueOf(msg.get("type"));
        if (type.equals("start")) {
            if (seat != 0) throw new TimewarException("Only the host can start the game.");
            if (game != null) throw new TimewarException("The game has already started.");
            if (seats.size() < 2) throw new TimewarException("Timewar needs at least 2 players.");
            game = new Game(seats.stream().map(s -> s.name).toList(), RANDOM.nextLong());
        } else if (type.equals("addBot")) {
            if (seat != 0) throw new TimewarException("Only the host can add a computer player.");
            if (game != null) throw new TimewarException("The game has already started.");
            addBot();
        } else if (game == null) {
            throw new TimewarException("The game has not started yet.");
        } else {
            game.act(seat, msg);
        }
        broadcast();
    }

    /** A player gone for a while loses their turn, so the others can go on. */
    synchronized void tick(long now, long graceMillis) {
        if (game == null || game.phase != Game.Phase.TURN) return;
        Seat s = seats.get(game.current);
        if (!s.connected() && now - s.disconnectedAt > graceMillis) {
            game.act(game.current, Map.of("type", "end"));
            broadcast();
        }
    }

    synchronized boolean finished() {
        return game != null && game.phase == Game.Phase.FINISHED;
    }

    synchronized boolean idleSince(long t) {
        return seats.stream().noneMatch(Seat::connected) && lastActivity < t;
    }

    private void touch() {
        lastActivity = System.currentTimeMillis();
    }

    synchronized Map<String, Object> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("started", game != null);
        List<Map<String, Object>> ps = new ArrayList<>();
        for (int i = 0; i < seats.size(); i++) {
            Seat s = seats.get(i);
            ps.add(Map.of("name", s.name, "connected", s.connected(), "host", i == 0, "bot", s.bot));
        }
        m.put("players", ps);
        return m;
    }

    private Map<String, Object> state(int seat) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", "state");
        m.put("room", summary());
        m.put("seat", seat);
        if (game != null) m.put("game", game.view(seat));
        return m;
    }

    synchronized void sendState(int seat, WebSocketSession ws) {
        send(ws, state(seat));
    }

    void send(WebSocketSession ws, Object payload) {
        try {
            ws.sendMessage(new TextMessage(json.apply(payload)));
        } catch (IOException | RuntimeException e) {
            // a dead connection is cleaned up when it closes
        }
    }

    private void broadcast() {
        scheduleBot();
        for (int i = 0; i < seats.size(); i++) {
            Map<String, Object> st = state(i);
            for (WebSocketSession ws : seats.get(i).sessions) send(ws, st);
        }
    }
}
