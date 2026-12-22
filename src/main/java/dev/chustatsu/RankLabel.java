package dev.chustatsu;

import java.util.Locale;

/** Finds the server's bold rank prefix without depending on a fixed rank name list. */
final class RankLabel {
    private RankLabel() {}

    static boolean hasBoldPrefix(String formatted, String username) {
        if (formatted == null || username == null) return false;
        int at = formatted.toLowerCase(Locale.ROOT).lastIndexOf(username.toLowerCase(Locale.ROOT));
        return at >= 0 && formatted.substring(0, at).toLowerCase(Locale.ROOT).contains("§l");
    }

    /** Returns the colored bold prefix before the name, or an empty string. */
    static String besideName(String formatted, String username) {
        if (formatted == null || username == null) return "";
        int at = formatted.toLowerCase(Locale.ROOT).lastIndexOf(username.toLowerCase(Locale.ROOT));
        if (at < 0) return "";
        String prefix = formatted.substring(0, at);
        int bold = prefix.lastIndexOf("§l");
        if (bold < 0) bold = prefix.lastIndexOf("§L");
        if (bold < 0) return "";
        String rank = FormatCodes.strip(prefix.substring(bold + 2)).replace('[', ' ').replace(']', ' ').trim();
        return rank.isBlank() ? "" : "§7" + FormatCodes.colorAt(prefix, bold) + rank;
    }
}
