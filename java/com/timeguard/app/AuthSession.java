package com.timeguard.app;

import android.os.SystemClock;

/**
 * Short-lived parent authentication. It expires after a while, after a long
 * trip to the background, and immediately whenever the guard locks the phone.
 */
public class AuthSession {

    private static final long SESSION_MS = 10 * 60_000L;
    private static final long PAUSE_GRACE_MS = 2 * 60_000L;

    private boolean authed;
    private long lockGeneration;
    private long expiresAtMono;
    private long pausedAtMono;

    public void begin() {
        authed = true;
        lockGeneration = GuardState.lockGeneration;
        expiresAtMono = SystemClock.elapsedRealtime() + SESSION_MS;
        pausedAtMono = 0L;
    }

    public void clear() {
        authed = false;
    }

    public boolean isAuthed() {
        return authed;
    }

    public void onPause() {
        if (authed) pausedAtMono = SystemClock.elapsedRealtime();
    }

    public boolean onResumeCheck() {
        long now = SystemClock.elapsedRealtime();
        boolean ok = authed
                && lockGeneration == GuardState.lockGeneration
                && now < expiresAtMono
                && (pausedAtMono == 0L || now - pausedAtMono <= PAUSE_GRACE_MS);
        pausedAtMono = 0L;
        if (!ok) authed = false;
        return authed;
    }

    public boolean checkValid() {
        long now = SystemClock.elapsedRealtime();
        boolean ok = authed
                && lockGeneration == GuardState.lockGeneration
                && now < expiresAtMono;
        if (!ok) authed = false;
        return authed;
    }
}
