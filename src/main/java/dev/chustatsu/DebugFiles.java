package dev.chustatsu;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.scoreboard.team.Team;

/** Writes diagnostics under config/chustatsu/debug while debug mode is enabled. */
final class DebugFiles {
    private static final DateTimeFormatter STAMP =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);

    private DebugFiles() {}

    static void denick(String detail) {
        if (!ChuStatsuConfig.debugMode) return;
        String line = Instant.now() + " " + detail;
        ChuStatsu.LOGGER.info("Denick {}", line);
        try {
            Files.writeString(folder().resolve("denick.log"), line + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) {
            ChuStatsu.LOGGER.error("Could not write denick debug log", error);
        }
    }

    /** Saves the raw player list and returns the file it was written to. */
    static Path saveTab(Minecraft mc, String header, String footer) throws IOException {
        StringBuilder data = new StringBuilder("ChuStatsu raw TAB snapshot\n")
            .append("Captured: ").append(Instant.now()).append('\n')
            .append("Header: ").append(header).append("\nFooter: ").append(footer)
            .append("\nPlayers:\n");
        for (PlayerInfo info : mc.getNetworkHandler().getOnlinePlayers()) {
            String name = info.getProfile().getName();
            Team team = TeamTracker.teamOf(mc, name);
            String formatted = TeamTracker.formattedName(mc, name, info);
            data.append("name=").append(name)
                .append(" | display=").append(info.getDisplayName() == null ? "<none>"
                    : info.getDisplayName().getFormattedString())
                .append(" | team=").append(team == null ? "<none>" : team.getName())
                .append(" | teamFormatted=").append(team == null ? "<none>" : team.getMemberDisplayName(name))
                .append(" | teamColor=").append(team == null ? "<none>" : team.getColor())
                .append(" | chosenFormatted=").append(formatted)
                .append(" | rank=").append(RankLabel.besideName(formatted, name))
                .append(" | ping=").append(info.getPing())
                .append(" | mode=").append(info.getGameMode()).append('\n');
        }
        Path file = folder().resolve("tab-" + STAMP.format(Instant.now()) + ".txt");
        Files.writeString(file, data, StandardCharsets.UTF_8);
        return file;
    }

    private static Path folder() throws IOException {
        Path folder = Minecraft.getInstance().gameDir.toPath().resolve("config/chustatsu/debug");
        Files.createDirectories(folder);
        return folder;
    }
}
