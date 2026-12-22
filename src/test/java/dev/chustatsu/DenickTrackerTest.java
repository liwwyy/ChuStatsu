package dev.chustatsu;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class DenickTrackerTest {
    @Test
    public void mapsOnlyUniqueWaitingRoomReplacement() {
        DenickTracker tracker = new DenickTracker();
        tracker.onTeam("red", 0, List.of("ActualName"), 1000, true);
        tracker.onTeam("red", 4, List.of("ActualName"), 1100, true);
        tracker.onTeam("red", 3, List.of("NickName"), 1200, true);
        assertEquals("ActualName", tracker.resolve("NickName"));
        tracker.reset();
        assertEquals("NickName", tracker.resolve("NickName"));
    }

    @Test
    public void ignoresAmbiguousLateAndInGameChanges() {
        DenickTracker tracker = new DenickTracker();
        tracker.onTeam("red", 0, List.of("ActualName"), 1000, true);
        tracker.onTeam("red", 4, List.of("ActualName"), 1100, true);
        tracker.onTeam("red", 3, List.of("NickName"), 3000, true);
        assertEquals("NickName", tracker.resolve("NickName"));
        tracker.onTeam("red", 4, List.of("NickName"), 3100, false);
        tracker.onTeam("red", 3, List.of("InGameNick"), 3200, false);
        assertEquals("InGameNick", tracker.resolve("InGameNick"));
        tracker.onTeam("blue", 0, List.of("One", "Two"), 4000, true);
        tracker.onTeam("blue", 4, List.of("One", "Two"), 4100, true);
        tracker.onTeam("blue", 3, List.of("Maybe"), 4200, true);
        assertEquals("Maybe", tracker.resolve("Maybe"));
    }

    @Test
    public void identifiesTheOrderedWaitingRoomRewritesFromThePacketFindings() {
        List<String> diagnostics = new ArrayList<>();
        DenickTracker tracker = new DenickTracker(diagnostics::add);
        tracker.onTeam("KGOEG", 0, List.of(), 1000, true);
        tracker.onTeam("KGOEG", 3, List.of("HandsomeproBoy"), 1010, true);
        tracker.onTeam("KGOEG", 3, List.of("EliteArmyGaming"), 1020, true);
        tracker.onTeam("KGOEG", 4, List.of("HandsomeproBoy"), 1100, true);
        tracker.onTeam("KGOEG", 3, List.of("Nimmuu"), 1110, true);
        tracker.onTeam("KGOEG", 4, List.of("EliteArmyGaming"), 1120, true);
        tracker.onTeam("KGOEG", 3, List.of("Nammmu"), 1130, true);
        assertEquals("HandsomeproBoy", tracker.resolve("Nimmuu"));
        assertEquals("EliteArmyGaming", tracker.resolve("Nammmu"));
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("mapped") && line.contains("nick=Nimmuu")));
    }

    @Test
    public void explainsAmbiguousAndGatedReplacementsWithoutGuessing() {
        List<String> diagnostics = new ArrayList<>();
        DenickTracker tracker = new DenickTracker(diagnostics::add);
        tracker.onTeam("waiting", 0, List.of("OriginalOne", "OriginalTwo"), 1000, false);
        tracker.onTeam("waiting", 4, List.of("OriginalOne"), 1100, false);
        tracker.onTeam("waiting", 3, List.of("NickOne"), 1110, false);
        assertEquals("NickOne", tracker.resolve("NickOne"));
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("outside_allowed_phase")));
        tracker.onTeam("waiting", 4, List.of("OriginalTwo"), 1200, true);
        tracker.onTeam("waiting", 4, List.of("NickOne"), 1210, true);
        tracker.onTeam("waiting", 3, List.of("AnotherNick"), 1220, true);
        assertEquals("AnotherNick", tracker.resolve("AnotherNick"));
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("ambiguous_removals")
            && line.contains("OriginalTwo")));
    }

    @Test
    public void sameNameRefreshCanResolveAnInterleavedRemoval() {
        DenickTracker tracker = new DenickTracker();
        tracker.onTeam("waiting", 0, List.of("NormalUser", "RealPlayer"), 1000, true);
        tracker.onTeam("waiting", 4, List.of("NormalUser"), 1100, true);
        tracker.onTeam("waiting", 4, List.of("RealPlayer"), 1110, true);
        tracker.onTeam("waiting", 3, List.of("NormalUser"), 1120, true);
        tracker.onTeam("waiting", 3, List.of("Disguise"), 1130, true);
        assertEquals("RealPlayer", tracker.resolve("Disguise"));
    }

    private static void swap(DenickTracker tracker, String original, String nick, long at, DenickTracker.Phase phase) {
        tracker.onTeam("waiting", 4, List.of(original), at, phase);
        tracker.onTeam("waiting", 3, List.of(nick), at + 10, phase);
    }

    @Test
    public void holdsSwapsSeenBeforeTheSidebarLoads() {
        DenickTracker tracker = new DenickTracker();
        swap(tracker, "RealPlayer", "Disguise", 1000, DenickTracker.Phase.UNKNOWN);
        assertEquals("Disguise", tracker.resolve("Disguise"));
        tracker.update(DenickTracker.Phase.ALLOWED, 2000);
        assertEquals("RealPlayer", tracker.resolve("Disguise"));
    }

    @Test
    public void dropsHeldSwapsFromAnotherPlace() {
        DenickTracker tracker = new DenickTracker();
        swap(tracker, "LobbyOne", "LobbyTwo", 1000, DenickTracker.Phase.UNKNOWN);
        tracker.update(DenickTracker.Phase.UNKNOWN, 6100);
        tracker.update(DenickTracker.Phase.ALLOWED, 6200);
        assertEquals("LobbyTwo", tracker.resolve("LobbyTwo"));
        swap(tracker, "LobbyThree", "LobbyFour", 7000, DenickTracker.Phase.UNKNOWN);
        tracker.onTeam("waiting", 1, List.of(), 7100, DenickTracker.Phase.UNKNOWN);
        tracker.update(DenickTracker.Phase.ALLOWED, 7200);
        assertEquals("LobbyFour", tracker.resolve("LobbyFour"));
    }

    @Test
    public void quitMessageBeforeOrAfterThePacketsRejectsASwap() {
        DenickTracker tracker = new DenickTracker();
        tracker.onChat("§bBedWars §8► §fLeaver §7has quit! (3/16)", 990);
        swap(tracker, "Leaver", "Joiner", 1000, DenickTracker.Phase.ALLOWED);
        assertEquals("Joiner", tracker.resolve("Joiner"));
        swap(tracker, "Joiner", "Another", 5000, DenickTracker.Phase.ALLOWED);
        assertEquals("Joiner", tracker.resolve("Another"));
        tracker.onChat("BedWars ► Joiner has quit! (3/16)", 5050);
        assertEquals("Another", tracker.resolve("Another"));
    }

    @Test
    public void movingBetweenTeamsDoesNotLeaveAStaleMember() {
        DenickTracker tracker = new DenickTracker();
        tracker.onTeam("lobby", 0, List.of("RealPlayer"), 900, true);
        tracker.onTeam("waiting", 0, List.of("RealPlayer"), 1000, true);
        swap(tracker, "RealPlayer", "Disguise", 1100, DenickTracker.Phase.ALLOWED);
        assertEquals("RealPlayer", tracker.resolve("Disguise"));
    }

    @Test
    public void nameDerivedUuidIdentifiesTheRealPlayerInEitherOrder() {
        UUID real = DenickTracker.offlineId("RealPlayer");
        DenickTracker tracker = new DenickTracker();
        tracker.onProfile(real, "RealPlayer", 1000);
        tracker.onProfile(real, "Disguise", 500_000);
        assertEquals("RealPlayer", tracker.resolve("disguise"));
        assertTrue(tracker.certain("Disguise"));

        tracker.reset();
        tracker.onProfile(real, "Disguise", 1000);
        assertEquals("Disguise", tracker.resolve("Disguise"));
        tracker.onProfile(real, "RealPlayer", 500_000);
        assertEquals("RealPlayer", tracker.resolve("Disguise"));
        assertEquals("RealPlayer", tracker.resolve("RealPlayer"));

        // The name can also be known from an entry that had an unrelated UUID.
        tracker.reset();
        tracker.onProfile(UUID.randomUUID(), "RealPlayer", 1000);
        tracker.onProfile(real, "Disguise", 2000);
        assertEquals("RealPlayer", tracker.resolve("Disguise"));
    }

    @Test
    public void randomUuidIsTrustedOnlyForAnImmediateRename() {
        UUID id = UUID.randomUUID();
        DenickTracker tracker = new DenickTracker();
        tracker.onProfile(id, "RealPlayer", 1000);
        tracker.onProfile(id, "Disguise", 2000);
        assertEquals("RealPlayer", tracker.resolve("Disguise"));
        tracker.onProfile(id, "RealPlayer", 3000);
        assertEquals("RealPlayer", tracker.resolve("RealPlayer"));

        tracker.reset();
        tracker.onProfile(id, "Disguise", 1000);
        tracker.onProfile(id, "RealPlayer", 60_000);
        assertEquals("RealPlayer", tracker.resolve("RealPlayer"));
    }
}
