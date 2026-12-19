package com.raccoon.printservice;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Small in-process rendezvous between the background print worker waiting for
 * the user to flip the paper stack and the UI (notification action or dialog)
 * that confirms or cancels the second pass of manual duplex printing.
 */
public final class ManualDuplexGate {

    public static final int RESULT_PENDING = 0;
    public static final int RESULT_CONFIRMED = 1;
    public static final int RESULT_CANCELLED = 2;
    public static final int RESULT_TIMEOUT = 3;

    private static final Map<String, State> STATES = new ConcurrentHashMap<>();
    private static final AtomicLong SEQUENCE = new AtomicLong(1L);

    private static final class State {
        volatile int result = RESULT_PENDING;
    }

    private ManualDuplexGate() {
    }

    public static String create() {
        String token = "raccoon_duplex_" + Long.toHexString(System.nanoTime())
                + "_" + SEQUENCE.getAndIncrement();
        STATES.put(token, new State());
        return token;
    }

    public static void confirm(String token) {
        State state = token == null ? null : STATES.get(token);
        if (state != null) {
            state.result = RESULT_CONFIRMED;
        }
    }

    public static void cancel(String token) {
        State state = token == null ? null : STATES.get(token);
        if (state != null) {
            state.result = RESULT_CANCELLED;
        }
    }

    public static int getResult(String token) {
        State state = token == null ? null : STATES.get(token);
        return state == null ? RESULT_CANCELLED : state.result;
    }

    public static void remove(String token) {
        if (token != null) {
            STATES.remove(token);
        }
    }
}
