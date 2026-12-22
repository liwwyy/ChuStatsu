package dev.chustatsu;

import dev.chustatsu.TableRenderer.Frame;
import dev.chustatsu.TableRenderer.Row;
import dev.chustatsu.stats.PikaStatsClient;
import dev.chustatsu.stats.StatsView;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.client.render.Window;
import net.minecraft.network.packet.s2c.play.PlayerInfoS2CPacket;
import net.minecraft.network.packet.s2c.play.TabListS2CPacket;
import net.minecraft.network.packet.s2c.play.TeamS2CPacket;
import net.minecraft.text.LiteralText;
import org.polyfrost.oneconfig.api.event.v1.events.ChatEvent;
import org.polyfrost.oneconfig.api.hud.v1.Section;

/** Samples game state on the client thread; API work remains on the service thread. */
public final class StatsController {
    private static final int DEFAULT_TAB_TOP = 10;
    private static final String[] NAMETAG_STATS = {"FKDR", "Level", "WLR", "Winstreak", "Final kills", "Wins", "Beds"};
    private static final String[] OTHER_PARTY_COLORS = {"§c", "§9", "§a", "§e", "§b", "§f", "§d", "§7"};
    private final PikaStatsClient api = new PikaStatsClient();
    private final SocialTracker social = new SocialTracker();
    private final ApiKeyCapture apiKeys = new ApiKeyCapture();
    private final DenickTracker denick = new DenickTracker(DebugFiles::denick);
    private final OtherPartyTracker otherParties = new OtherPartyTracker();
    private final TeamTracker teams = new TeamTracker();
    private final TableRenderer hudTable = new TableRenderer(false, this::displayName, this::secondaryName);
    private final TableRenderer tabTable = new TableRenderer(true, this::displayName, this::secondaryName);
    /** Sampled every tick, because scanning the scoreboard for each nametag and frame is expensive. */
    private PikaContext.SidebarState sidebar = PikaContext.sidebarState(null);
    private List<Row> rows = List.of();
    private Map<String, StatsView> views = Map.of();
    /** Nicks currently shown with their real player's statistics, keyed by lowercase nick. */
    private Map<String, String> revealed = Map.of();
    private Map<String, Integer> otherPartyGroups = Map.of();
    private int ticks;
    private String pendingLookup;
    private String matchOverview;
    private String rawTabHeader = "";
    private String rawTabFooter = "";
    private TableHud.TabTable positionedTabHandle;
    private Object denickScoreboard;
    private boolean apiKeyHintShown;

    public void tick() {
        if (ChuStatsuConfig.migrateNameColumns()) ChuStatsu.saveConfig();
        Minecraft mc = Minecraft.getInstance();
        sidebar = PikaContext.sidebarState(mc);
        if (++ticks % 20 != 0) return;
        requestApiKey(mc);
        hintApiKey(mc);
        denick.update(denickPhase(sidebar), System.currentTimeMillis());
        boolean apiAllowed = apiAllowed(mc);
        if (apiAllowed) answerLookup(mc);
        if (!ChuStatsuConfig.enabled || !allowed(mc)) {
            clear(mc);
            return;
        }
        String self = mc.player.getName();
        social.updateLocalName(self);
        if (apiAllowed) fetch(self);
        social.updateFriends(api.friendsFor(self));
        List<String> names = new ArrayList<>();
        for (PlayerInfo info : onlinePlayers(mc)) names.add(info.getProfile().getName());
        teams.prepare(mc, sidebar.inGame());
        groupOtherArrivals(names);
        if (sidebar.waiting()) names.sort(Comparator.comparingInt(this::socialRank));
        else if (sidebar.inGame()) teams.sort(mc, names, Function.identity(), ChuStatsuConfig.sortMatchTeams);
        List<Row> next = new ArrayList<>();
        Map<String, StatsView> nextViews = new HashMap<>();
        Map<String, String> nextRevealed = new HashMap<>();
        for (String name : names.subList(0, Math.min(ChuStatsuConfig.maxApiPlayers, names.size()))) {
            PlayerInfo info = TeamTracker.playerInfo(mc, name);
            StatsView view = apiAllowed ? fetchVisible(name) : StatsView.loading(name);
            if (!view.username().equalsIgnoreCase(name)) nextRevealed.put(name.toLowerCase(Locale.ROOT), view.username());
            next.add(new Row(name, view, info == null ? -1 : info.getPing(), null));
            nextViews.putIfAbsent(name.toLowerCase(Locale.ROOT), view);
        }
        if (sidebar.waiting() && ChuStatsuConfig.sortHud) next.sort(waitingOrder(ChuStatsuConfig.hudSortStat));
        rows = List.copyOf(next);
        views = nextViews;
        revealed = nextRevealed;
    }

    private void requestApiKey(Minecraft mc) {
        boolean onPika = PikaContext.onPika(mc);
        if (apiKeys.shouldRequest(onPika ? mc.getNetworkHandler() : null,
            ChuStatsuConfig.enabled && ChuStatsuConfig.automaticApiKey,
            onPika && !sidebar.waiting() && !sidebar.inGame(), ChuStatsuConfig.apiKey,
            api.authenticationFailed(), System.currentTimeMillis())) {
            mc.player.sendChat("/apikey");
        }
    }

    private void answerLookup(Minecraft mc) {
        if (pendingLookup == null) return;
        StatsView result = fetchVisible(pendingLookup);
        if (result.status() == StatsView.Status.LOADING) return;
        tell(mc, chatSummary(result));
        pendingLookup = null;
    }

    private StatsView fetch(String name) {
        return api.get(name, ChuStatsuConfig.mode, ChuStatsuConfig.period, ChuStatsuConfig.cacheSeconds);
    }

    /** Fetches a visible player's statistics, following a nick to its real player. */
    private StatsView fetchVisible(String name) {
        String real = ChuStatsuConfig.denickEnabled ? denick.resolve(name) : name;
        if (real.equalsIgnoreCase(name)) return fetch(name);
        if (!denick.certain(name)) {
            // A team replacement can also be an ordinary join, but then the name has its own profile.
            StatsView own = fetch(name);
            if (own.status() != StatsView.Status.NICKED) return own;
        }
        return fetch(real);
    }

    private void hintApiKey(Minecraft mc) {
        if (!PikaContext.onPika(mc)) {
            apiKeyHintShown = false;
            return;
        }
        boolean missing = ApiKeyCapture.normalize(ChuStatsuConfig.apiKey).isEmpty();
        if (apiKeyHintShown || !ChuStatsuConfig.enabled || ChuStatsuConfig.automaticApiKey
            || !missing && !api.authenticationFailed()) return;
        apiKeyHintShown = true;
        tell(mc, "§bChuStatsu §7" + (missing ? "An API key is required." : "The API key was rejected.")
            + " Run §f/apikey§7, then §f/setapikey <key>§7.");
    }

    private void clear(Minecraft mc) {
        teams.prepare(mc, false);
        rows = List.of();
        views = Map.of();
        revealed = Map.of();
        hudTable.clearRows();
        tabTable.clearRows();
        otherPartyGroups = Map.of();
        otherParties.setWaiting(false);
        if (!PikaContext.onPika(mc)) {
            social.reset();
            denick.reset();
            matchOverview = null;
        }
    }

    private void groupOtherArrivals(List<String> names) {
        boolean grouping = sidebar.waiting() && ChuStatsuConfig.detectOtherParties;
        otherParties.setWaiting(grouping);
        Map<String, Integer> groups = new HashMap<>();
        if (grouping) {
            for (String name : names) {
                int group = otherParties.group(name, ChuStatsuConfig.otherPartyWindowMs, social::isParty);
                if (group >= 0) groups.put(name.toLowerCase(Locale.ROOT), group);
            }
        }
        otherPartyGroups = groups;
    }

    public void renderHud() {
        Minecraft mc = Minecraft.getInstance();
        if (!ChuStatsuConfig.enabled || !ChuStatsuConfig.hudEnabled) {
            hudTable.hide();
            return;
        }
        if (!allowed(mc) || rows.isEmpty()) {
            hudTable.hide();
            hudTable.clearRows();
            return;
        }
        boolean show = visible(ChuStatsuConfig.hudAlwaysShow, ChuStatsuConfig.hudShowWaiting,
            ChuStatsuConfig.hudShowInGame)
            && !(ChuStatsuConfig.hideHudWhileTab && mc.options.playerListKey.isPressed());
        TableStyle style = TableStyle.hud();
        float progress = hudTable.progress(style, show);
        if (progress <= 0f) return;
        Frame frame = hudTable.measure(mc, style, rows, ChuStatsuConfig.hudMaxPlayers,
            visibleColumns(mc, false), ChuStatsuConfig.hudShowHeader && apiAllowed(mc));
        TableHud.HudTable handle = TableHud.active(TableHud.HudTable.class);
        if (handle != null && handle.getHidden()) {
            hudTable.hide();
            return;
        }
        if (handle != null) handle.size(frame.panelWidth() + 2 * style.insetX(), frame.panelHeight() + 2 * style.insetY());
        int x = handle == null ? 8 : Math.round(handle.getX()) + style.insetX();
        int y = handle == null ? 8 : Math.round(handle.getY()) + style.insetY();
        float scale = handle == null ? 1f : handle.getEffectiveScale();
        hudTable.draw(mc, new Window(mc), style, frame, x, y, scale, show, progress, null);
    }

    public void renderTab() {
        Minecraft mc = Minecraft.getInstance();
        if (!ChuStatsuConfig.enabled || !ChuStatsuConfig.tabEnabled || mc.getNetworkHandler() == null) {
            tabTable.hide();
            return;
        }
        boolean pressed = mc.options != null && mc.options.playerListKey.isPressed();
        if (mc.options != null && !pressed && tabTable.isHidden()) return;
        if (!allowed(mc)) {
            tabTable.hide();
            return;
        }
        boolean show = pressed && tabVisible();
        TableStyle style = TableStyle.tab();
        float progress = tabTable.progress(style, show);
        if (progress <= 0f) return;
        teams.prepare(mc, sidebar.inGame());
        List<Row> players = tabRows(mc);
        if (players.isEmpty()) {
            tabTable.hide();
            tabTable.clearRows();
            return;
        }
        int limit = Math.min(ChuStatsuConfig.tabMaxPlayers, players.size());
        Frame frame = tabTable.measure(mc, style, players.subList(0, limit), limit,
            visibleColumns(mc, true), ChuStatsuConfig.tabShowHeader && apiAllowed(mc));
        TableHud.TabTable handle = TableHud.active(TableHud.TabTable.class);
        if (handle != null && handle.getHidden()) {
            tabTable.hide();
            return;
        }
        String overview = ChuStatsuConfig.tabMatchOverview && sidebar.inGame() ? matchOverview : null;
        if (handle != null) {
            handle.size(frame.panelWidth() + 2 * style.insetX(),
                frame.panelHeight() + 2 * style.insetY() + (overview == null ? 0 : 15));
            centerNewTab(handle);
        }
        Window window = new Window(mc);
        float scale = handle == null ? 1f : handle.getEffectiveScale();
        boolean centered = handle == null
            || handle.getSection() == Section.TopCenter && Math.abs(handle.getRelativeX()) < .5f;
        int x = centered ? centeredTabX((int) window.getScaledWidth(), frame.panelWidth(), scale)
            : Math.round(handle.getX()) + style.insetX();
        int y = (handle == null ? DEFAULT_TAB_TOP : Math.round(handle.getY())) + style.insetY();
        tabTable.draw(mc, window, style, frame, x, y, scale, show, progress, overview);
    }

    private List<Row> tabRows(Minecraft mc) {
        List<Row> players = new ArrayList<>();
        for (PlayerInfo info : onlinePlayers(mc)) {
            String name = info.getProfile().getName();
            players.add(new Row(name, viewFor(name), info.getPing(), info));
        }
        teams.sort(mc, players, Row::name, sidebar.inGame() && ChuStatsuConfig.sortMatchTeams);
        if (sidebar.waiting() && ChuStatsuConfig.sortTab) players.sort(waitingOrder(ChuStatsuConfig.tabSortStat));
        return players;
    }

    public boolean shouldSuppressVanillaTab() {
        // Own the vanilla overlay throughout this context, including another mod's hide animation.
        return ChuStatsuConfig.enabled && ChuStatsuConfig.tabEnabled && allowed(Minecraft.getInstance())
            && (!tabTable.isHidden() || tabVisible());
    }

    private void centerNewTab(TableHud.TabTable handle) {
        if (handle == positionedTabHandle) return;
        positionedTabHandle = handle;
        if (shouldCenterNewTab(handle.getSection(), handle.getLayoutRefW(),
            handle.getRelativeX(), handle.getRelativeY())) {
            handle.setSection(Section.TopCenter);
            handle.setRelativeX(0f);
            handle.setRelativeY(DEFAULT_TAB_TOP);
        }
    }

    record TabPosition(float x, float y) {}

    static TabPosition defaultTabPosition(float layoutWidth, float scaledWidth) {
        return new TabPosition((layoutWidth - scaledWidth) / 2f, DEFAULT_TAB_TOP);
    }

    static boolean shouldCenterNewTab(Section section, float layoutRefWidth, float relativeX, float relativeY) {
        // Repair only the known old startup fallback; never guess from a user's horizontal offset.
        return section == Section.TopLeft && layoutRefWidth <= 0f
            && Math.abs(relativeX - 8f) < .01f && Math.abs(relativeY - 26f) < .01f;
    }

    static int centeredTabX(int screenWidth, int panelWidth, float scale) {
        return Math.round((screenWidth - (panelWidth + 14) * scale) / 2f) + 7;
    }

    private String displayName(String name) {
        Minecraft mc = Minecraft.getInstance();
        boolean inGame = sidebar.inGame();
        PlayerInfo info = TeamTracker.playerInfo(mc, name);
        if (inGame && info != null && TeamTracker.spectating(info))
            return (ChuStatsuConfig.spectatorTeamColor ? teams.identity(mc, name).color() : "§7") + "§o" + name;
        if (inGame) return teams.identity(mc, name).color() + name;
        if (ChuStatsuConfig.highlightParty && social.isParty(name)) return "§d" + name;
        if (ChuStatsuConfig.highlightFriends && social.isFriend(name)) return "§6" + name;
        Integer group = sidebar.waiting() && ChuStatsuConfig.detectOtherParties
            && !social.isParty(name) && !social.isFriend(name)
            ? otherPartyGroups.get(name.toLowerCase(Locale.ROOT)) : null;
        return (group == null ? "§f" : OTHER_PARTY_COLORS[group % OTHER_PARTY_COLORS.length]) + name;
    }

    private String secondaryName(String name) {
        String real = denickedName(name);
        if (real != null) return "§7§o" + real;
        Minecraft mc = Minecraft.getInstance();
        return RankLabel.besideName(TeamTracker.formattedName(mc, name, TeamTracker.playerInfo(mc, name)), name);
    }

    /** Returns the real name behind a nick, or null when there is none to show. */
    private String denickedName(String name) {
        return ChuStatsuConfig.denickEnabled && ChuStatsuConfig.showDenickedName && name != null
            ? revealed.get(name.toLowerCase(Locale.ROOT)) : null;
    }

    public String decorateTabName(String name, String original) {
        Minecraft mc = Minecraft.getInstance();
        if (!ChuStatsuConfig.enabled || !ChuStatsuConfig.tabEnabled || !allowed(mc) || !tabVisible()) return original;
        StatsView view = viewFor(name);
        String real = denickedName(name);
        String decorated = real == null ? original : original + " §8→ " + real;
        String status = ColumnLayout.status(view);
        if (status != null) return decorated + " §8│ " + status;
        PlayerInfo info = TeamTracker.playerInfo(mc, name);
        int ping = info == null ? -1 : info.getPing();
        StringBuilder display = new StringBuilder();
        for (String column : visibleColumns(mc, true)) {
            if (!display.isEmpty()) display.append(" §8│ ");
            if (ColumnLayout.isName(column)) display.append(decorated);
            else display.append("§7").append(column).append(": §b").append(ColumnLayout.cell(column, name, view, ping,
                column.equals("HP") ? TableRenderer.health(mc, name) : null));
        }
        return display.toString();
    }

    public String decorateNametag(String name, String original) {
        if (ChuStatsuConfig.nametagDisplayMode == 0) return original;
        String value = nametagValue(name);
        return value == null ? original : original + " §7[" + value + "§7]";
    }

    public String nametagValue(String name) {
        if (!ChuStatsuConfig.enabled || !ChuStatsuConfig.nametagEnabled || !allowed(Minecraft.getInstance())
            || !visible(ChuStatsuConfig.nametagAlwaysShow, ChuStatsuConfig.nametagShowWaiting,
                ChuStatsuConfig.nametagShowInGame)) return null;
        StatsView view = viewFor(name);
        String stat = NAMETAG_STATS[Math.max(0, Math.min(ChuStatsuConfig.nametagStat, NAMETAG_STATS.length - 1))];
        return view == null || view.status() != StatsView.Status.READY ? null : view.nametagValue(stat);
    }

    private StatsView viewFor(String name) {
        return name == null ? null : views.get(name.toLowerCase(Locale.ROOT));
    }

    public void onChatReceive(ChatEvent.Receive event) {
        Minecraft mc = Minecraft.getInstance();
        if (PikaContext.onPika(mc)) {
            String key = apiKeys.observe(event.getFullyUnformattedMessage(), System.currentTimeMillis());
            if (key != null) {
                event.cancelled = true;
                ChuStatsuConfig.apiKey = key;
                ChuStatsu.saveConfig();
                tell(mc, "§bChuStatsu §7API key saved.");
                return;
            }
            social.observeChat(event.getFullyUnformattedMessage());
            denick.onChat(event.getFullyUnformattedMessage(), System.currentTimeMillis());
        }
    }

    public void onChatSend(ChatEvent.Send event) {
        String message = event.message == null ? "" : event.message.trim();
        if (message.equalsIgnoreCase("/chustatsu") || message.equalsIgnoreCase("/chuoverlay")) {
            event.cancelled = true;
            ChuStatsu.openConfig();
            return;
        }
        if (message.equalsIgnoreCase("/setapikey") || message.toLowerCase(Locale.ROOT).startsWith("/setapikey ")) {
            // Always cancelled, so a key never reaches the server, even a mistyped one.
            event.cancelled = true;
            setApiKey(Minecraft.getInstance(), message.substring("/setapikey".length()));
            return;
        }
        if (message.equalsIgnoreCase("/stats") || message.toLowerCase(Locale.ROOT).startsWith("/stats ")) {
            event.cancelled = true;
            String[] parts = message.split("\\s+", 2);
            Minecraft mc = Minecraft.getInstance();
            if (parts.length != 2 || !PlayerNames.valid(parts[1])) {
                tell(mc, "§bChuStatsu §7Usage: /stats <player>");
            } else {
                pendingLookup = parts[1];
                tell(mc, "§bChuStatsu §7Loading " + parts[1] + "...");
            }
        }
    }

    private void setApiKey(Minecraft mc, String input) {
        String key = ApiKeyCapture.parseManual(input);
        if (key == null) {
            tell(mc, input.isBlank() ? "§bChuStatsu §7Usage: /setapikey <key>. Run /apikey on PikaNetwork to get one."
                : "§bChuStatsu §cThat is not an API key. §7Keys start with pika_ and have no spaces.");
            return;
        }
        ChuStatsuConfig.apiKey = key;
        api.retryKey();
        ChuStatsu.saveConfig();
        tell(mc, "§bChuStatsu §7API key saved.");
    }

    private static String chatSummary(StatsView stats) {
        if (stats.status() != StatsView.Status.READY) {
            return "§bChuStatsu §f" + stats.username() + " §7" + stats.message();
        }
        return "§bChuStatsu §f" + stats.username() + " §7FKDR §b" + stats.fkdr()
            + " §7WLR §b" + stats.wlr() + " §7Level §b" + stats.value("Level")
            + " §7Wins §b" + stats.value("Wins") + " §7Beds §b" + stats.value("Beds");
    }

    public void observeTeam(TeamS2CPacket packet) {
        // Teams arrive before the player and sidebar do, and are tracked even while denicking is off.
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null || !PikaContext.onPikaServer(mc)) return;
        if (denickScoreboard != mc.world.getScoreboard()) {
            denickScoreboard = mc.world.getScoreboard();
            denick.resetTeams();
        }
        DenickTracker.Phase phase = denickPhase(PikaContext.sidebarState(mc));
        if (packet.getAction() == 3 || packet.getAction() == 4)
            DebugFiles.denick("packet team=" + packet.getName() + " action=" + packet.getAction()
                + " members=" + packet.getMembers() + " phase=" + phase);
        try {
            denick.onTeam(packet.getName(), packet.getAction(), packet.getMembers(),
                System.currentTimeMillis(), phase);
        } catch (RuntimeException error) {
            StringWriter trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            DebugFiles.denick("failed reason=exception team=" + packet.getName()
                + " action=" + packet.getAction() + " members=" + packet.getMembers()
                + " phase=" + phase + " error=" + trace);
        }
    }

    private static DenickTracker.Phase denickPhase(PikaContext.SidebarState sidebar) {
        if (!ChuStatsuConfig.denickWaitingOnly || sidebar.waiting()) return DenickTracker.Phase.ALLOWED;
        return sidebar.inGame() ? DenickTracker.Phase.BLOCKED : DenickTracker.Phase.UNKNOWN;
    }

    public void observeTabList(TabListS2CPacket packet) {
        if (packet == null) return;
        String header = packet.getHeader() == null ? "" : packet.getHeader().getFormattedString();
        String footer = packet.getFooter() == null ? "" : packet.getFooter().getFormattedString();
        rawTabHeader = header;
        rawTabFooter = footer;
        matchOverview = MatchOverview.parse(header + "\n" + footer);
    }

    public void dumpTabData() {
        Minecraft mc = Minecraft.getInstance();
        if (!ChuStatsuConfig.debugMode || mc.getNetworkHandler() == null) return;
        try {
            Path file = DebugFiles.saveTab(mc, rawTabHeader, rawTabFooter);
            tell(mc, "§bChuStatsu §7Saved raw TAB data: " + file.getFileName());
            ChuStatsu.LOGGER.info("Saved raw TAB snapshot to {}", file);
        } catch (IOException error) {
            ChuStatsu.LOGGER.error("Could not save raw TAB snapshot", error);
            tell(mc, "§cChuStatsu could not save raw TAB data");
        }
    }

    public void observePlayerInfo(PlayerInfoS2CPacket packet) {
        if (!PikaContext.onPikaServer(Minecraft.getInstance())) return;
        boolean add = packet.getAction() == PlayerInfoS2CPacket.Action.ADD_PLAYER;
        boolean remove = packet.getAction() == PlayerInfoS2CPacket.Action.REMOVE_PLAYER;
        if (!add && !remove) return;
        long now = System.currentTimeMillis();
        for (PlayerInfoS2CPacket.Entry entry : packet.getEntries()) {
            if (entry.getProfile() == null) continue;
            String name = entry.getProfile().getName();
            if (add) denick.onProfile(entry.getProfile().getId(), name, now);
            if (!ChuStatsuConfig.detectOtherParties) continue;
            if (add) otherParties.arrived(name, now);
            else otherParties.left(name);
        }
    }

    private static void tell(Minecraft mc, String message) {
        if (mc.player != null) mc.player.addMessage(new LiteralText(message));
    }

    private static List<PlayerInfo> onlinePlayers(Minecraft mc) {
        List<PlayerInfo> players = new ArrayList<>();
        if (mc.getNetworkHandler() == null) return players;
        for (PlayerInfo info : mc.getNetworkHandler().getOnlinePlayers())
            if (PlayerNames.valid(info.getProfile().getName())) players.add(info);
        return players;
    }

    private List<String> visibleColumns(Minecraft mc, boolean tab) {
        return ColumnLayout.visible(tab ? ChuStatsuConfig.tabColumns : ChuStatsuConfig.hudColumns,
            tab, apiAllowed(mc), sidebar.inGame());
    }

    private boolean allowed(Minecraft mc) {
        return PikaContext.active(mc, ChuStatsuConfig.bedWarsOnly, ChuStatsuConfig.onlyOnPika, sidebar);
    }

    private boolean apiAllowed(Minecraft mc) {
        return !ChuStatsuConfig.apiOnlyInMatchOrWaiting
            || mc != null && mc.player != null && !mc.isSingleplayer()
                && (sidebar.waiting() || sidebar.inGame());
    }

    private boolean tabVisible() {
        return visible(ChuStatsuConfig.tabAlwaysShow, ChuStatsuConfig.tabShowWaiting, ChuStatsuConfig.tabShowInGame);
    }

    private boolean visible(boolean always, boolean waiting, boolean inGame) {
        return always || waiting && sidebar.waiting() || inGame && sidebar.inGame();
    }

    private Comparator<Row> waitingOrder(int sortStat) {
        return Comparator.comparingInt((Row row) -> socialRank(row.name()))
            .thenComparing(row -> row.stats() == null ? null : row.stats().sortValue(sortStat),
                Comparator.nullsLast(Comparator.reverseOrder()));
    }

    private int socialRank(String name) {
        if (ChuStatsuConfig.partyFirst && social.isParty(name)) return 0;
        if (ChuStatsuConfig.friendsAfterParty && social.isFriend(name)) return 1;
        return 2;
    }
}
