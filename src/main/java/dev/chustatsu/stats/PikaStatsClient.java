package dev.chustatsu.stats;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.LongSupplier;
import dev.chustatsu.ApiKeyCapture;
import dev.chustatsu.ChuStatsu;
import dev.chustatsu.ChuStatsuConfig;
import dev.chustatsu.PlayerNames;
import net.fabricmc.loader.api.FabricLoader;

/** Bounded, asynchronous reader for the public PikaNetwork profile API. */
public final class PikaStatsClient {
    private static final String BASE = "https://stats.pika-network.net/api/profile/";
    private static final String[] MODES = {"ALL_MODES", "SOLO", "DOUBLES", "QUAD"};
    private static final String[] PERIODS = {"total", "weekly", "monthly", "yearly"};
    private static final long REQUEST_SPACING_MS = 550L;
    private final ExecutorService worker = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "ChuStatsu Pika API");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    private final String base;
    private final BooleanSupplier debugLogging;
    private final Supplier<String> apiKey;
    private final LongSupplier cacheClock;
    private final String userAgent;
    private volatile String rejectedKey;
    private final Map<String, ProfileData> profiles = new ConcurrentHashMap<>();
    private final AtomicInteger queued = new AtomicInteger();
    private volatile long blockedUntil;
    private final AtomicLong nextRequestAt = new AtomicLong();

    private record Entry(StatsView view, long fetchedAt, CompletableFuture<StatsView> pending, String credential) {}
    private record ProfileData(Integer level, String guild, String rank, Set<String> friends, long fetchedAt) {}

    public PikaStatsClient() { this(BASE, () -> ChuStatsuConfig.debugMode, () -> ChuStatsuConfig.apiKey, System::currentTimeMillis, modVersion()); }

    PikaStatsClient(String base) { this(base, () -> "local-test-key"); }

    PikaStatsClient(String base, Supplier<String> apiKey) { this(base, apiKey, System::currentTimeMillis); }

    PikaStatsClient(String base, Supplier<String> apiKey, LongSupplier cacheClock) {
        this(base, () -> false, apiKey, cacheClock, "test");
    }

    private PikaStatsClient(String base, BooleanSupplier debugLogging, Supplier<String> apiKey,
                            LongSupplier cacheClock, String version) {
        this.base = base;
        this.debugLogging = debugLogging;
        this.apiKey = apiKey;
        this.cacheClock = cacheClock;
        this.userAgent = "ChuStatsu/" + version + " Minecraft-1.8.9";
    }

    private static String modVersion() {
        return FabricLoader.getInstance().getModContainer("chustatsu")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("dev");
    }

    public boolean authenticationFailed() {
        String key = ApiKeyCapture.normalize(apiKey.get());
        return !key.isEmpty() && key.equals(rejectedKey);
    }

    /** Allows a key the player entered again to be tried after an earlier rejection. */
    public void retryKey() {
        rejectedKey = null;
    }

    public StatsView get(String username, int mode, int period, int ttlSeconds) {
        if (!PlayerNames.valid(username)) {
            return StatsView.error(String.valueOf(username), StatsView.Status.ERROR, "Invalid name");
        }
        int m = Math.max(0, Math.min(mode, MODES.length - 1));
        int p = Math.max(0, Math.min(period, PERIODS.length - 1));
        String key = username.toLowerCase(Locale.ROOT) + ':' + m + ':' + p;
        long now = cacheClock.getAsLong();
        Entry existing = cache.get(key);
        String credential = ApiKeyCapture.normalize(apiKey.get());
        if (credential.isEmpty() || credential.equals(rejectedKey)) {
            return existing != null && existing.view != null && existing.view.status() == StatsView.Status.READY
                ? existing.view : StatsView.error(username, StatsView.Status.ERROR,
                    credential.isEmpty() ? "API key required" : "Invalid API key");
        }
        long lifetime = existing != null && existing.view != null && existing.view.status() == StatsView.Status.ERROR
            ? (existing.view.rateLimited() || !credential.equals(existing.credential) ? 0L : 30_000L)
            : Math.max(300, ttlSeconds) * 1000L;
        if (existing != null && existing.pending == null && existing.view != null && now - existing.fetchedAt < lifetime) {
            return existing.view;
        }
        if (existing != null && existing.pending != null && credential.equals(existing.credential)) {
            return existing.view == null || existing.view.status() == StatsView.Status.ERROR
                ? StatsView.loading(username) : existing.view;
        }
        if (System.currentTimeMillis() < blockedUntil || queued.get() >= 40) {
            return existing == null || existing.view == null ? StatsView.loading(username) : existing.view;
        }
        if (cache.size() >= 256) cache.entrySet().removeIf(e -> e.getValue().pending == null && now - e.getValue().fetchedAt > 600_000L);
        queued.incrementAndGet();
        CompletableFuture<StatsView> future = new CompletableFuture<>();
        // Publish the pending entry before the worker can finish a fast local or cached response.
        Entry pending = new Entry(existing == null ? null : existing.view, now, future, credential);
        cache.put(key, pending);
        future.whenComplete((result, error) -> {
            StatsView next = error == null ? result : StatsView.error(username, StatsView.Status.ERROR, "API unavailable");
            if (next.status() == StatsView.Status.ERROR && existing != null && existing.view != null
                && existing.view.status() == StatsView.Status.READY) next = existing.view;
            cache.replace(key, pending, new Entry(next, cacheClock.getAsLong(), null, credential));
        });
        worker.execute(() -> {
            try {
                future.complete(System.currentTimeMillis() < blockedUntil
                    ? StatsView.error(username, StatsView.Status.ERROR, "Rate limited") : fetch(username, m, p, credential));
            } catch (Throwable error) {
                future.completeExceptionally(error);
            } finally {
                queued.decrementAndGet();
            }
        });
        return existing == null || existing.view == null || existing.view.status() == StatsView.Status.ERROR
            ? StatsView.loading(username) : existing.view;
    }

    public void close() {
        worker.shutdownNow();
    }

    public Set<String> friendsFor(String username) {
        if (username == null) return null;
        ProfileData profile = profiles.get(username.toLowerCase(Locale.ROOT));
        return profile == null ? null : profile.friends;
    }

    private StatsView fetch(String username, int mode, int period, String credential) {
        String encoded = URLEncoder.encode(username, StandardCharsets.UTF_8);
        String profileUrl = base + encoded;
        ProfileData profileData = profiles.get(username.toLowerCase(Locale.ROOT));
        try {
            if (profileData == null || System.currentTimeMillis() - profileData.fetchedAt > 600_000L) {
                JsonObject profile = read(profileUrl, credential);
                profileData = parseProfile(profile);
                if (profiles.size() >= 256) profiles.values().removeIf(old ->
                    System.currentTimeMillis() - old.fetchedAt > 600_000L);
                profiles.put(username.toLowerCase(Locale.ROOT), profileData);
            }
        } catch (ApiStatus e) {
            if (e.code == 401 || e.code == 403) return StatsView.error(username, StatsView.Status.ERROR, "Invalid API key");
            if (e.code == 400 || e.code == 404) return StatsView.error(username, StatsView.Status.NICKED, "Nicked");
            if (e.code == 429) return StatsView.error(username, StatsView.Status.ERROR, "Rate limited");
        } catch (IOException | RuntimeException e) {
            // A profile failure does not prevent reading leaderboard statistics.
        }
        try {
            JsonObject data = read(profileUrl + "/leaderboard?type=bedwars&interval=" + PERIODS[period] + "&mode=" + MODES[mode], credential);
            return parseLeaderboard(username, profileData, data);
        } catch (ApiStatus e) {
            if (e.code == 401 || e.code == 403) return StatsView.error(username, StatsView.Status.ERROR, "Invalid API key");
            if (e.code == 204) return new StatsView(username, StatsView.Status.API_DISABLED,
                profileData == null ? null : profileData.level, null, null, null, null,
                null, null, null, null, "API disabled");
            if (e.code == 400 || e.code == 404) return StatsView.error(username, StatsView.Status.NO_STATS, "No stats");
            if (e.code == 429) return StatsView.error(username, StatsView.Status.ERROR, "Rate limited");
            return StatsView.error(username, StatsView.Status.ERROR, "API HTTP " + e.code);
        } catch (IOException | RuntimeException e) {
            return StatsView.error(username, StatsView.Status.ERROR, "API unavailable");
        }
    }

    static StatsView parseLeaderboard(String username, Integer level, JsonObject data) {
        return parseLeaderboard(username, new ProfileData(level, null, null, Set.of(), 0), data);
    }

    private static StatsView parseLeaderboard(String username, ProfileData profile, JsonObject data) {
        Integer wins = stat(data, username, "Wins");
        Integer losses = stat(data, username, "Losses");
        Integer kills = stat(data, username, "Final kills");
        Integer deaths = stat(data, username, "Final deaths");
        Integer winstreak = stat(data, username, "Highest winstreak reached");
        Integer beds = stat(data, username, "Beds destroyed");
        if (beds == null) beds = stat(data, username, "Beds broken");
        StatsView.Status status = wins == null && losses == null && kills == null && deaths == null
            && winstreak == null && beds == null
            ? StatsView.Status.NO_STATS : StatsView.Status.READY;
        return new StatsView(username, status, profile == null ? null : profile.level,
            wins, losses, kills, deaths, winstreak, beds,
            profile == null ? null : profile.guild, profile == null ? null : profile.rank,
            status == StatsView.Status.READY ? "" : "No stats");
    }

    private static ProfileData parseProfile(JsonObject profile) {
        JsonObject levelData = object(profile, "rank");
        JsonObject clan = object(profile, "clan");
        String guild = clan != null && clan.has("name") ? string(clan.get("name")) : null;
        Set<String> friends = new HashSet<>();
        JsonArray friendEntries = profile.has("friends") && profile.get("friends").isJsonArray()
            ? profile.getAsJsonArray("friends") : null;
        if (friendEntries != null) {
            for (JsonElement item : friendEntries) {
                if (!item.isJsonObject()) continue;
                String name = string(item.getAsJsonObject().get("username"));
                if (PlayerNames.valid(name)) friends.add(name.toLowerCase(Locale.ROOT));
            }
        }
        String rank = null;
        JsonArray ranks = profile.has("ranks") && profile.get("ranks").isJsonArray() ? profile.getAsJsonArray("ranks") : null;
        if (ranks != null) {
            for (JsonElement item : ranks) {
                if (!item.isJsonObject()) continue;
                JsonObject candidate = item.getAsJsonObject();
                String server = string(candidate.get("server")).toLowerCase(Locale.ROOT);
                if (server.matches("games|minigames|bedwars|global|network|all")) {
                    rank = string(candidate.has("displayName") ? candidate.get("displayName") : candidate.get("name"));
                    break;
                }
            }
        }
        return new ProfileData(levelData == null ? null : integer(levelData.get("level")), guild, rank,
            Set.copyOf(friends),
            System.currentTimeMillis());
    }

    private static Integer stat(JsonObject data, String username, String label) {
        JsonObject group = object(data, label);
        if (group == null) return null;
        JsonArray entries = group.has("entries") && group.get("entries").isJsonArray() ? group.getAsJsonArray("entries") : null;
        if (entries == null) return null;
        for (JsonElement element : entries) {
            if (!element.isJsonObject()) continue;
            JsonObject row = element.getAsJsonObject();
            if (username.equalsIgnoreCase(string(row.get("id")))) return integer(row.get("value"));
        }
        return null;
    }

    private static String string(JsonElement value) {
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static Integer integer(JsonElement value) {
        if (value == null || value.isJsonNull()) return null;
        try {
            double n = value.getAsDouble();
            return n < 0 || !Double.isFinite(n) ? null : (int) Math.round(n);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonObject object(JsonObject data, String key) {
        return data != null && data.has(key) && data.get(key).isJsonObject() ? data.getAsJsonObject(key) : null;
    }

    private JsonObject read(String address, String credential) throws IOException {
        long now = System.currentTimeMillis();
        if (now < blockedUntil) throw new ApiStatus(429);
        long reservedAt = nextRequestAt.getAndUpdate(previous ->
            Math.max(previous, now) + REQUEST_SPACING_MS);
        long wait = Math.max(0L, reservedAt - now);
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Pika request interrupted", e);
            }
        }
        if (System.currentTimeMillis() < blockedUntil) throw new ApiStatus(429);
        if (credential.equals(rejectedKey)) throw new ApiStatus(401);
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        try {
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("X-Api-Key", credential);
            connection.setRequestProperty("User-Agent", userAgent);
            int code = connection.getResponseCode();
            if ((code == 401 || code == 403) && credential.equals(ApiKeyCapture.normalize(apiKey.get())))
                rejectedKey = credential;
            if (code == 429) {
                long receivedAt = System.currentTimeMillis();
                long delay = retryAfterMillis(connection.getHeaderField("Retry-After"), receivedAt);
                blockedUntil = Math.max(blockedUntil, receivedAt + delay);
                if (debugLogging.getAsBoolean())
                    ChuStatsu.LOGGER.warn("Pika API rate limited (HTTP 429); pausing requests for {} seconds",
                        Math.max(1L, (blockedUntil - receivedAt + 999L) / 1000L));
                throw new ApiStatus(code);
            }
            if (code != 200) throw new ApiStatus(code);
            try (InputStream stream = connection.getInputStream()) {
                byte[] body = stream.readNBytes(1_048_577);
                if (body.length > 1_048_576) throw new IOException("Pika response exceeds 1 MiB");
                JsonElement json = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
                if (!json.isJsonObject()) throw new IOException("Pika response is not an object");
                return json.getAsJsonObject();
            }
        } finally {
            connection.disconnect();
        }
    }

    static long retryAfterMillis(String value, long now) {
        if (value != null) {
            try {
                return Math.max(1_000L, Math.min(120_000L, Long.parseLong(value.trim()) * 1000L));
            } catch (NumberFormatException ignored) {
                try {
                    long deadline = ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                    return Math.max(1_000L, Math.min(120_000L, deadline - now));
                } catch (RuntimeException ignoredDate) {
                    // Fall through to the conservative default.
                }
            }
        }
        return 10_000L;
    }

    private static final class ApiStatus extends IOException {
        final int code;
        ApiStatus(int code) { super("HTTP " + code); this.code = code; }
    }
}
