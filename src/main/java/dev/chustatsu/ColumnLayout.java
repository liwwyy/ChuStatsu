package dev.chustatsu;

import dev.chustatsu.stats.StatsView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Keeps OneConfig's ordered, checkable column selection safe for rendering. */
public final class ColumnLayout {
    private static final Set<String> HUD = Set.of("Head", "Dynamic name box", "Static name box", "Rank", "FKDR", "Level", "WLR", "Winstreak",
        "Final kills", "Wins", "Beds", "Guild", "Ping");
    private static final Set<String> TAB = Set.of("Head", "Dynamic name box", "Static name box", "Rank", "FKDR", "Level", "WLR", "Winstreak",
        "Final kills", "Wins", "Beds", "Guild", "Ping", "HP");

    private ColumnLayout() {}

    public static List<String> selected(String[] configured, boolean tab) {
        Set<String> allowed = tab ? TAB : HUD;
        Set<String> seen = new HashSet<>();
        ArrayList<String> columns = new ArrayList<>();
        if (configured != null) {
            for (String name : configured) {
                String migrated = "Name".equals(name) ? "Dynamic name box" : name;
                if (allowed.contains(migrated) && seen.add(migrated)) columns.add(migrated);
            }
        }
        return columns.isEmpty() ? List.of("Dynamic name box") : List.copyOf(columns);
    }

    public static String cell(String column, String visibleName, StatsView stats, int ping, String hp) {
        if (isName(column)) return visibleName;
        if (column.equals("Head")) return "";
        if (column.equals("Ping")) return PingText.format(ping, ChuStatsuConfig.removePingMs);
        if (column.equals("HP")) return hp == null ? "?" : hp;
        if (column.equals("Level") && stats != null && stats.level() != null) return stats.value("Level");
        if (column.equals("Level") && stats != null && status(stats) != null) return "§8-";
        if (stats == null || stats.status() == StatsView.Status.LOADING) return "...";
        if (stats.status() != StatsView.Status.READY) {
            String status = status(stats);
            return status != null ? status : "§c" + stats.message();
        }
        return stats.value(column);
    }

    public static String header(String column) {
        return switch (column) {
            case "Head" -> "";
            case "Dynamic name box", "Static name box" -> "NAME";
            case "Level" -> "LVL";
            case "Winstreak" -> "HWS";
            case "Final kills" -> "FK";
            case "HP" -> "§c❤";
            default -> column.toUpperCase(Locale.ROOT);
        };
    }

    public static boolean isName(String column) {
        return "Dynamic name box".equals(column) || "Static name box".equals(column);
    }

    public static String status(StatsView stats) {
        if (stats == null) return null;
        return switch (stats.status()) {
            case NICKED -> "§5NICKED";
            case API_DISABLED -> "§cAPI DISABLED";
            case NO_STATS -> "§7NO STATS";
            case ERROR -> stats.rateLimited() ? "§cRATELIMITED"
                : "§c" + (stats.message() == null || stats.message().isBlank()
                    ? "API ERROR" : stats.message().toUpperCase(Locale.ROOT));
            default -> null;
        };
    }

    /** Applies the current game context to the configured columns. */
    static List<String> visible(String[] configured, boolean tab, boolean apiAllowed, boolean inGame) {
        List<String> selected = selected(configured, tab);
        if (!apiAllowed) {
            List<String> names = selected.stream().filter(column -> column.equals("Head") || isName(column)).toList();
            return names.stream().anyMatch(ColumnLayout::isName) ? names
                : names.isEmpty() ? List.of("Dynamic name box") : List.of("Head", "Dynamic name box");
        }
        // The dynamic name box already shows the rank.
        boolean dynamicName = selected.contains("Dynamic name box");
        List<String> visible = selected.stream()
            .filter(column -> !dynamicName || !column.equals("Rank"))
            .filter(column -> !column.equals("HP") || !ChuStatsuConfig.hpOnlyInGame || inGame)
            .toList();
        return visible.isEmpty() ? List.of("Dynamic name box") : visible;
    }

    static boolean isStatistic(String column) {
        return !column.equals("Head") && !isName(column) && !column.equals("Ping") && !column.equals("HP");
    }

    /** Returns the first and last columns that a row's status text replaces, or null for none. */
    static int[] statusSpan(List<String> columns, StatsView view) {
        boolean includeLevel = view == null || view.level() == null;
        int name = -1;
        for (int i = 0; i < columns.size(); i++)
            if (isName(columns.get(i))) { name = i; break; }
        if (view != null && view.status() == StatsView.Status.ERROR) {
            int first = -1, last = -1;
            for (int i = name + 1; i < columns.size(); i++) {
                if (!isStatistic(columns.get(i))) continue;
                if (first < 0) first = i;
                last = i;
            }
            if (first >= 0) return new int[] {first, last};
        }
        int[] preferred = findStatusRun(columns, name + 1, includeLevel);
        return preferred == null ? findStatusRun(columns, 0, includeLevel) : preferred;
    }

    private static int[] findStatusRun(List<String> columns, int from, boolean includeLevel) {
        int start = -1;
        for (int i = from; i < columns.size(); i++) {
            if (isStatistic(columns.get(i)) && (includeLevel || !columns.get(i).equals("Level"))) {
                if (start < 0) start = i;
            } else if (start >= 0) return new int[] {start, i - 1};
        }
        return start < 0 ? null : new int[] {start, columns.size() - 1};
    }
}
