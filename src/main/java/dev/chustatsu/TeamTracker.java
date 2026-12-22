package dev.chustatsu;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.scoreboard.team.Team;
import net.minecraft.world.WorldSettings;

/** Reads scoreboard teams and remembers a player's match team while they spectate. */
final class TeamTracker {
    record Identity(String name, String color) {}

    private final Map<String, Identity> tracked = new HashMap<>();
    private Object world;

    void prepare(Minecraft mc, boolean inGame) {
        if (world != mc.world || !inGame) {
            tracked.clear();
            world = mc.world;
        }
        if (!inGame || mc.getNetworkHandler() == null) return;
        Set<String> online = new HashSet<>();
        for (PlayerInfo info : mc.getNetworkHandler().getOnlinePlayers()) {
            String name = info.getProfile().getName();
            if (name == null) continue;
            online.add(name.toLowerCase(Locale.ROOT));
            if (!spectating(info)) identity(mc, name);
        }
        tracked.keySet().retainAll(online);
    }

    Identity identity(Minecraft mc, String name) {
        String key = name.toLowerCase(Locale.ROOT);
        PlayerInfo info = playerInfo(mc, name);
        Identity previous = tracked.get(key);
        if (info != null && spectating(info) && previous != null) return previous;
        Team team = teamOf(mc, name);
        Identity current = new Identity(team == null ? "" : team.getName(),
            nameColor(team, name, formattedName(mc, name, info)));
        if (info != null && !spectating(info)) tracked.put(key, current);
        return current;
    }

    <T> void sort(Minecraft mc, List<T> players, Function<T, String> name, boolean byColor) {
        Map<String, Identity> identities = new HashMap<>();
        for (T player : players) identities.computeIfAbsent(name.apply(player), key -> identity(mc, key));
        Function<T, Identity> team = player -> identities.get(name.apply(player));
        Comparator<T> order = Comparator.comparing(player -> team.apply(player).name(), String.CASE_INSENSITIVE_ORDER);
        if (byColor) {
            Comparator<T> color = Comparator.comparingInt(player ->
                TeamOrder.rank(team.apply(player).color(), team.apply(player).name()));
            order = color.thenComparing(order);
        }
        players.sort(order.thenComparing(name, String.CASE_INSENSITIVE_ORDER));
    }

    static boolean spectating(PlayerInfo info) {
        return info.getGameMode() == WorldSettings.GameMode.SPECTATOR;
    }

    static PlayerInfo playerInfo(Minecraft mc, String name) {
        return mc.getNetworkHandler() == null ? null : mc.getNetworkHandler().getOnlinePlayer(name);
    }

    static Team teamOf(Minecraft mc, String name) {
        return mc.world == null ? null : mc.world.getScoreboard().getTeamOfMember(name);
    }

    /** Chooses whichever of the TAB name and the team name carries the player's rank or color. */
    static String formattedName(Minecraft mc, String name, PlayerInfo info) {
        String display = info == null || info.getDisplayName() == null
            ? null : info.getDisplayName().getFormattedString();
        Team team = teamOf(mc, name);
        String teamName = team == null ? null : team.getMemberDisplayName(name);
        if (hasColor(team) && "§f".equals(FormatCodes.colorAt(teamName, lastIndexOf(teamName, name))))
            teamName = team.getColor() + teamName;
        if (display != null && RankLabel.hasBoldPrefix(display, name)) return display;
        if (teamName != null && RankLabel.hasBoldPrefix(teamName, name)) return teamName;
        if (display != null && !"§f".equals(FormatCodes.colorAt(display, display.length()))) return display;
        return teamName != null ? teamName : display != null ? display : "§f" + name;
    }

    private static String nameColor(Team team, String name, String formatted) {
        if (team != null) {
            String teamColor = hasColor(team) ? team.getColor().toString() : null;
            if (teamColor != null && !"§f".equals(teamColor)) return teamColor;
            String textColor = colorOfName(team.getMemberDisplayName(name), name);
            if (!"§f".equals(textColor)) return textColor;
            if (teamColor != null) return teamColor;
        }
        return colorOfName(formatted, name);
    }

    private static String colorOfName(String formatted, String name) {
        int at = lastIndexOf(formatted, name);
        return FormatCodes.colorAt(formatted, at < 0 ? formatted.length() : at);
    }

    private static boolean hasColor(Team team) {
        return team != null && team.getColor() != null && team.getColor().isColor();
    }

    private static int lastIndexOf(String formatted, String name) {
        return formatted.toLowerCase(Locale.ROOT).lastIndexOf(name.toLowerCase(Locale.ROOT));
    }
}
