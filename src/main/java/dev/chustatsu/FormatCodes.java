package dev.chustatsu;

import java.util.regex.Pattern;

/** Helpers for Minecraft's section-sign formatting codes. */
final class FormatCodes {
    private static final Pattern CODE = Pattern.compile("(?i)§[0-9a-fk-or]");

    private FormatCodes() {}

    static String strip(String text) {
        return CODE.matcher(text).replaceAll("");
    }

    /** Returns the color in effect just before {@code end}, or white when none was set. */
    static String colorAt(String formatted, int end) {
        String color = "§f";
        for (int i = 0; i + 1 < end; i++) {
            if (formatted.charAt(i) == '§') {
                char code = Character.toLowerCase(formatted.charAt(++i));
                if ("0123456789abcdef".indexOf(code) >= 0) color = "§" + code;
            }
        }
        return color;
    }
}
