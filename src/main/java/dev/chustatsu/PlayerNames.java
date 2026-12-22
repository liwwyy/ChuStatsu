package dev.chustatsu;

import java.util.regex.Pattern;

/** Recognizes real account names; servers also list decorative fake players. */
public final class PlayerNames {
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private PlayerNames() {}

    public static boolean valid(String name) {
        return name != null && VALID.matcher(name).matches();
    }
}
