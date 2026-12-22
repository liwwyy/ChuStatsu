package dev.chustatsu;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Links nicks to real names from two kinds of evidence. A shared player UUID is certain. A single
 * player replacing another on the same team is only likely, because one player may leave just as
 * another joins; callers should also check that the visible name has no profile of its own.
 */
public final class DenickTracker {
    /** Whether the current place allows team replacements to count as evidence. */
    enum Phase {
        ALLOWED,
        /** The sidebar has not identified the place yet, so hold the evidence for a moment. */
        UNKNOWN,
        BLOCKED
    }

    private static final long WINDOW_MS = 1_500;
    private static final long CONFIRM_MS = 5_000;
    private static final long QUIT_MS = 3_000;
    private static final long RENAME_MS = 10_000;
    private static final int MAX_IDENTITIES = 8_192;
    private static final Pattern QUIT = Pattern.compile("^BedWars\\s*►\\s*([A-Za-z0-9_]{3,16}) has quit!.*");

    private final Map<String, Set<String>> teams = new HashMap<>();
    private final Map<String, List<Change>> removed = new HashMap<>();
    private final Map<String, Alias> candidates = new HashMap<>();
    private final Map<String, Alias> aliases = new HashMap<>();
    private final Map<UUID, Identity> identities = new HashMap<>();
    private final Map<String, Long> quits = new HashMap<>();
    private final Consumer<String> diagnostic;

    private record Change(String key, String originalName, long time) {}
    private record Alias(String realName, boolean certain, String team, long time) {}
    private record Identity(String name, long firstSeen) {}

    public DenickTracker() {
        this(message -> {});
    }

    public DenickTracker(Consumer<String> diagnostic) {
        this.diagnostic = diagnostic;
    }

    /** Records a TAB entry. The server may keep a player's UUID when it replaces their name. */
    void onProfile(UUID id, String name, long now) {
        if (id == null || !PlayerNames.valid(name)) return;
        if (identities.size() > MAX_IDENTITIES) identities.clear();
        UUID derived = offlineId(name);
        boolean ownId = id.equals(derived);
        Identity known = identities.get(id);
        boolean renamed = known != null && !known.name.equalsIgnoreCase(name);
        if (id.version() == 3 && !ownId || renamed)
            diagnostic.accept("profile name=" + name + " uuidVersion=" + id.version()
                + " knownAs=" + (known == null ? "<none>" : known.name));
        // Remember the UUID an offline-mode server would derive, so a nick keeping it can be matched.
        identities.put(derived, new Identity(name, now));
        if (ownId) {
            // This is the UUID's true name, so any earlier name for it was the nick.
            aliases.remove(key(name));
            if (renamed) learn(known.name, name, now);
        } else if (!renamed) {
            identities.putIfAbsent(id, new Identity(name, now));
        } else if (id.equals(offlineId(known.name))) {
            learn(name, known.name, now);
        } else if (key(resolve(known.name)).equals(key(name))) {
            // The player took their nick off again.
            aliases.remove(key(name));
        } else if (now - known.firstSeen <= RENAME_MS) {
            // A random UUID does not say which name is real, so trust only a swap right after arrival.
            learn(name, known.name, now);
        }
    }

    private void learn(String nick, String realName, long now) {
        candidates.remove(key(nick));
        Alias old = aliases.put(key(nick), new Alias(realName, true, null, now));
        if (old == null || !old.certain || !old.realName.equalsIgnoreCase(realName))
            diagnostic.accept("mapped nick=" + nick + " original=" + realName + " reason=shared_uuid");
    }

    public void onTeam(String team, int action, Collection<String> members, long now, boolean tracking) {
        onTeam(team, action, members, now, tracking ? Phase.ALLOWED : Phase.BLOCKED);
    }

    void onTeam(String team, int action, Collection<String> members, long now, Phase phase) {
        if (team == null) {
            diagnostic.accept("failed reason=null_team action=" + action);
            return;
        }
        String id = team.toLowerCase(Locale.ROOT);
        if (action == 1) {
            teams.remove(id);
            removed.remove(id);
            // A proxy removes every team on a server switch, so unconfirmed evidence is from the old place.
            candidates.values().removeIf(alias -> id.equals(alias.team));
            return;
        }
        if (action == 0) {
            Set<String> roster = validMembers(members);
            leaveOtherTeams(id, roster);
            teams.put(id, roster);
            removed.remove(id);
            return;
        }
        if (action != 3 && action != 4) return;
        boolean knownRoster = teams.containsKey(id);
        Set<String> roster = teams.computeIfAbsent(id, ignored -> new HashSet<>());
        Set<String> changes = validMembers(members);
        if (action == 3) leaveOtherTeams(id, changes);
        if (phase == Phase.BLOCKED || changes.size() != 1) {
            removed.remove(id);
            if (action == 3) roster.addAll(changes);
            else roster.removeAll(changes);
            diagnostic.accept("skipped reason=" + (phase == Phase.BLOCKED ? "outside_allowed_phase" : "non_single_valid_member")
                + " team=" + team + " action=" + action + " members=" + members
                + " validCount=" + changes.size());
            return;
        }
        String name = changes.iterator().next();
        String suppliedName = members.stream().filter(member -> member != null
            && member.equalsIgnoreCase(name)).findFirst().orElse(name);
        List<Change> pending = removed.computeIfAbsent(id, ignored -> new ArrayList<>());
        pending.removeIf(change -> {
            long age = now - change.time;
            if (age >= 0 && age <= WINDOW_MS) return false;
            diagnostic.accept("failed reason=removal_expired team=" + team
                + " original=" + change.originalName + " elapsedMs=" + age);
            return true;
        });
        if (action == 4) {
            // A team first seen here had members before tracking began, so accept its removals.
            if (!roster.remove(name) && knownRoster) {
                diagnostic.accept("failed reason=removed_name_not_in_team team=" + team + " name=" + name);
                return;
            }
            pending.add(new Change(name, suppliedName, now));
            if (pending.size() > 32) {
                pending.clear();
                diagnostic.accept("failed reason=too_many_pending_removals team=" + team);
            } else {
                diagnostic.accept("candidate team=" + team + " original=" + suppliedName
                    + " pending=" + pending.size());
            }
            return;
        }
        if (!roster.add(name)) {
            diagnostic.accept("failed reason=added_name_already_in_team team=" + team + " name=" + name);
            return;
        }
        if (pending.removeIf(change -> change.key.equals(name))) {
            diagnostic.accept("skipped reason=same_name_roster_refresh team=" + team + " name=" + name);
            return;
        }
        pending.removeIf(change -> {
            if (!quitRecently(change.key, now)) return false;
            diagnostic.accept("skipped reason=original_quit team=" + team + " original=" + change.originalName);
            return true;
        });
        if (pending.isEmpty()) {
            diagnostic.accept("failed reason=no_recent_same_team_removal team=" + team + " nick=" + name);
            return;
        }
        if (pending.size() != 1) {
            diagnostic.accept("failed reason=ambiguous_removals team=" + team + " nick=" + name
                + " candidates=" + pending.stream().map(Change::originalName).toList());
            pending.clear();
            return;
        }
        Change previous = pending.remove(0);
        if (present(previous.key)) {
            diagnostic.accept("failed reason=original_still_on_team team=" + team + " nick=" + name
                + " original=" + previous.originalName);
            return;
        }
        Alias existing = aliases.get(name);
        if (existing != null && existing.certain) return;
        Alias alias = new Alias(previous.originalName, false, id, now);
        if (phase == Phase.ALLOWED) aliases.put(name, alias);
        else candidates.put(name, alias);
        diagnostic.accept((phase == Phase.ALLOWED ? "mapped" : "held") + " team=" + team + " nick=" + suppliedName
            + " original=" + previous.originalName
            + " reason=unique_same_team_remove_add elapsedMs=" + (now - previous.time));
    }

    /** Settles held evidence once the sidebar shows where the player is. */
    void update(Phase phase, long now) {
        quits.values().removeIf(time -> now - time > QUIT_MS);
        if (candidates.isEmpty()) return;
        if (phase == Phase.ALLOWED) {
            candidates.forEach((nick, alias) -> {
                aliases.put(nick, alias);
                diagnostic.accept("mapped nick=" + nick + " original=" + alias.realName + " reason=held_until_waiting_room");
            });
            candidates.clear();
        } else if (phase == Phase.BLOCKED) candidates.clear();
        else candidates.values().removeIf(alias -> now - alias.time > CONFIRM_MS);
    }

    /** A real departure explains a removal, whether its message arrives before or after the packets. */
    void onChat(String raw, long now) {
        if (raw == null) return;
        Matcher quit = QUIT.matcher(FormatCodes.strip(raw).trim());
        if (!quit.matches()) return;
        String name = key(quit.group(1));
        quits.put(name, now);
        candidates.values().removeIf(alias -> explainedBy(alias, name, now));
        aliases.values().removeIf(alias -> explainedBy(alias, name, now));
    }

    private static boolean explainedBy(Alias alias, String quitter, long now) {
        return !alias.certain && key(alias.realName).equals(quitter) && now - alias.time <= QUIT_MS;
    }

    private boolean quitRecently(String name, long now) {
        Long time = quits.get(name);
        return time != null && now - time <= QUIT_MS;
    }

    /** The client scoreboard keeps each player on one team, so joining one leaves the others. */
    private void leaveOtherTeams(String id, Set<String> names) {
        teams.forEach((team, roster) -> { if (!team.equals(id)) roster.removeAll(names); });
    }

    private boolean present(String name) {
        for (Set<String> roster : teams.values()) if (roster.contains(name)) return true;
        return false;
    }

    private static Set<String> validMembers(Collection<String> members) {
        Set<String> names = new HashSet<>();
        if (members == null) return names;
        for (String member : members) {
            if (PlayerNames.valid(member)) names.add(member.toLowerCase(Locale.ROOT));
        }
        return names;
    }

    /** Returns the most likely real name, or the visible name when nothing is known. */
    public String resolve(String visibleName) {
        if (visibleName == null) return null;
        String name = visibleName;
        // A nick can replace another nick; the limit guards against a cycle.
        for (int i = 0; i < 4; i++) {
            Alias alias = aliases.get(key(name));
            if (alias == null) break;
            name = alias.realName;
        }
        return name;
    }

    boolean certain(String visibleName) {
        Alias alias = aliases.get(key(visibleName));
        return alias != null && alias.certain;
    }

    /** Forgets teams from a replaced scoreboard while keeping the nicks already found. */
    void resetTeams() {
        teams.clear();
        removed.clear();
        candidates.clear();
    }

    public void reset() {
        resetTeams();
        aliases.clear();
        identities.clear();
        quits.clear();
    }

    /** The UUID that an offline-mode server or proxy assigns to a name. */
    static UUID offlineId(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
