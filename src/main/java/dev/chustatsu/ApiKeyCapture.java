package dev.chustatsu;

import java.util.regex.Pattern;

/** Tracks a server key response without accepting keys from ordinary player chat. */
public final class ApiKeyCapture {
    private static final Pattern KEY = Pattern.compile("pika_[A-Za-z0-9_-]{16,128}");
    private Object connection;
    private long joinedAt;
    private long nextAttempt;
    private long captureUntil;
    private int attempts;

    boolean shouldRequest(Object currentConnection, boolean automatic, boolean inLobby,
                          String key, boolean rejected, long now) {
        if (connection != currentConnection) {
            connection = currentConnection;
            joinedAt = now;
            nextAttempt = 0;
            captureUntil = 0;
            attempts = 0;
        }
        if (connection == null || !automatic || !inLobby || attempts >= 3
            || now - joinedAt < 3_000L || now < nextAttempt
            || (!normalize(key).isEmpty() && !rejected)) return false;
        attempts++;
        nextAttempt = now + 60_000L;
        return true;
    }

    String observe(String message, long now) {
        if (message == null) return null;
        for (String line : FormatCodes.strip(message).split("\\R")) {
            String plain = line.trim();
            // The prefix and whole-line match exclude a player's echoed copy of the response.
            if (plain.equalsIgnoreCase("(!) Your stats API key:")) {
                captureUntil = now + 10_000L;
            } else if (captureUntil != 0 && now <= captureUntil && KEY.matcher(plain).matches()) {
                captureUntil = 0;
                return plain;
            }
        }
        return null;
    }

    /** Returns a key typed by the player, or null when it cannot be one. */
    static String parseManual(String input) {
        String key = normalize(input);
        return key.length() > "pika_".length() && key.startsWith("pika_") ? key : null;
    }

    public static String normalize(String key) {
        if (key == null) return "";
        String trimmed = key.trim();
        if (trimmed.length() > 256 || trimmed.chars().anyMatch(c -> c < 33 || c > 126)) return "";
        return trimmed;
    }
}
