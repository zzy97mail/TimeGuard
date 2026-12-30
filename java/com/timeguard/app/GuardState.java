package com.timeguard.app;

/**
 * Tiny process-wide state shared between the service, accessibility service
 * and activities. All fields are written on the main thread.
 */
public class GuardState {
    public static volatile boolean lockActivityVisible = false;
    public static volatile String currentPackage = null;
    public static volatile long dialerGraceUntil = 0L;
    public static volatile long overlaySuppressUntil = 0L;
    public static volatile String dialerPackage = null;
    /** Incremented every time the guard enters the locked state. */
    public static volatile long lockGeneration = 0L;
    /** True while the guard logically considers the phone locked. */
    public static volatile boolean locked = false;
    /** True while the phone/dialer is intentionally being kept usable. */
    public static volatile boolean phoneUiActive = false;
}
