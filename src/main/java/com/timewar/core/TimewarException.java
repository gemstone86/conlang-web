package com.timewar.core;

/** A move the rules don't allow; the message is shown to the player. */
public class TimewarException extends RuntimeException {
    public TimewarException(String message) {
        super(message);
    }
}
