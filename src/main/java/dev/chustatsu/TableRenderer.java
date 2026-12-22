package dev.chustatsu;

import dev.chustatsu.stats.StatsView;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiElement;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.client.render.Window;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardObjective;
import org.lwjgl.opengl.GL11;

/** Measures, animates, and draws one statistics table. The HUD and TAB each own an instance. */
final class TableRenderer {
    private static final int ROW_HEIGHT = 11;
    private static final int HEAD_WIDTH = 18;
    private static final int BADGE_WIDTH = 12;
    private static final int NAME_INSET = 3;
    private static final int DIVIDER_COLOR = 0x80B6C4D0;
    private static final int ROW_STRIPE = 0x11FFFFFF;

    /** {@code info} is null for HUD rows, which look up their head when drawn and never show a badge. */
    record Row(String name, StatsView stats, int ping, PlayerInfo info) {}

    /** Measured table. The panel follows the table's size with a resize animation. */
    record Frame(List<String> columns, int[] widths, List<Row> rows, List<TableLayoutMotion.Display<Row>> displayRows,
                 int tableWidth, int panelWidth, int panelHeight, boolean header, long now) {
        int topRows() { return header ? 2 : 0; }
        int tableHeight() { return ROW_HEIGHT * (rows.size() + topRows()); }
    }

    private final boolean tab;
    private final UnaryOperator<String> displayName;
    private final UnaryOperator<String> secondaryName;
    private final TableMotion visibility = new TableMotion();
    private final TableLayoutMotion<Row> layout = new TableLayoutMotion<>();

    TableRenderer(boolean tab, UnaryOperator<String> displayName, UnaryOperator<String> secondaryName) {
        this.tab = tab;
        this.displayName = displayName;
        this.secondaryName = secondaryName;
    }

    void hide() { visibility.snapHidden(); }

    boolean isHidden() { return visibility.isHidden(); }

    void clearRows() { layout.clear(); }

    float progress(TableStyle style, boolean show) {
        if (ChuStatsuConfig.lowPerformanceMode || animation(style, show) == 0) {
            visibility.snap(show);
            return show ? 1f : 0f;
        }
        return visibility.progress(show, now(), style.showDuration(), style.hideDuration());
    }

    /** Column widths fit every given row, although only the first {@code limit} are drawn. */
    Frame measure(Minecraft mc, TableStyle style, List<Row> rows, int limit, List<String> columns, boolean header) {
        Map<String, String> names = new HashMap<>();
        for (Row row : rows) names.put(row.name, displayName.apply(row.name));
        int[] widths = new int[columns.size()];
        for (int c = 0; c < columns.size(); c++) {
            String column = columns.get(c);
            if (column.equals("Head")) {
                widths[c] = HEAD_WIDTH;
                continue;
            }
            widths[c] = FontText.width(ColumnLayout.header(column)) + columnPadding();
            for (Row row : rows) {
                if (ColumnLayout.status(row.stats) != null && !ColumnLayout.isName(column)
                    && !(column.equals("Level") && row.stats.level() != null)) continue;
                int content = FontText.width(cell(mc, column, names.get(row.name), row));
                if (ColumnLayout.isName(column)) {
                    content += NAME_INSET;
                    if (ClientBadge.visible(row.info)) content += BADGE_WIDTH;
                }
                if (column.equals("Dynamic name box")) {
                    String secondary = secondaryName.apply(row.name);
                    if (!secondary.isEmpty()) content += FontText.width(secondary) + 5;
                }
                widths[c] = Math.max(widths[c], content + columnPadding());
            }
        }
        for (Row row : rows) ensureStatusWidth(columns, widths, row.stats);
        int tableWidth = 0;
        for (int width : widths) tableWidth += width;
        if (header) tableWidth = Math.max(tableWidth, FontText.width(title()) + 2 * style.insetX());

        List<Row> shown = rows.subList(0, Math.min(limit, rows.size()));
        long now = now();
        int resize = style.resizeDuration();
        List<TableLayoutMotion.Display<Row>> displayRows = layout.update(shown, Row::name, now,
            style.exitDuration(), resize, !ChuStatsuConfig.lowPerformanceMode, style.exitAnimation() != 0);
        layout.size(tableWidth, ROW_HEIGHT * (shown.size() + (header ? 2 : 0)), now, resize);
        return new Frame(columns, widths, shown, displayRows, tableWidth,
            Math.max(1, Math.round(layout.width(now, resize))),
            Math.max(1, Math.round(layout.height(now, resize))), header, now);
    }

    /** Draws with the first cell at {@code x, y}. The optional overview sits below the panel. */
    void draw(Minecraft mc, Window window, TableStyle style, Frame frame, int x, int y, float scale,
              boolean show, float progress, String overview) {
        int left = x - style.insetX(), top = y - style.insetY();
        int outerWidth = frame.panelWidth + 2 * style.insetX();
        int outerHeight = frame.panelHeight + 2 * style.insetY();
        GL11.glPushMatrix();
        GL11.glTranslatef(left, top, 0);
        GL11.glScalef(scale, scale, 1f);
        GL11.glTranslatef(-left, -top, 0);
        applyMotion(TableMotion.pose(animation(style, show), progress), x, y, frame.tableWidth, frame.tableHeight());
        PanelStyle.panel(left, top, left + outerWidth, top + outerHeight, style.opacity(), style.glass());
        BackgroundImages.draw(tab, left, top, outerWidth, outerHeight);
        // Scissoring cannot follow the show and hide poses, so clip only a settled table.
        boolean clipped = progress >= .999f;
        if (clipped) beginClip(mc, window, left, top, outerWidth, outerHeight, scale);
        if (frame.header) drawHeader(frame, x, y);
        for (int i = 0; i < frame.displayRows.size(); i++) drawRow(mc, style, frame, i, x, y);
        if (style.columnDividers()) drawDividers(frame, x, y);
        if (clipped) GL11.glPopAttrib();
        if (overview != null) {
            int width = FontText.width(overview);
            int overviewX = x + (frame.tableWidth - width) / 2;
            int overviewY = y + frame.panelHeight + 11;
            PanelStyle.rounded(overviewX - 5, overviewY - 3, overviewX + width + 5, overviewY + 10, 6, 0xA0101820);
            FontText.draw(overview, overviewX, overviewY);
        }
        GL11.glPopMatrix();
    }

    private static void drawHeader(Frame frame, int x, int y) {
        String title = title();
        float at = x + (frame.panelWidth - FontText.width(title)) / 2f;
        FontText.drawColored("Chu", at, y + 1, 0xF5B6D8);
        at += FontText.width("Chu");
        FontText.drawColored("statsu", at, y + 1, 0xF9E6A6);
        at += FontText.width("statsu");
        FontText.draw(title.substring("Chustatsu".length()), at, y + 1);
        int cellX = x;
        for (int c = 0; c < frame.columns.size(); c++) {
            String column = frame.columns.get(c);
            if (!column.equals("Head")) {
                String header = "§e" + ColumnLayout.header(column);
                FontText.draw(header, textX(column, header, cellX, frame.widths[c]), y + 12);
            }
            cellX += frame.widths[c];
        }
    }

    private void drawRow(Minecraft mc, TableStyle style, Frame frame, int index, int x, int y) {
        var animated = frame.displayRows.get(index);
        Row row = animated.value();
        int cellX = x + rowOffsetX(style, animated, frame.now);
        int rowY = y + ROW_HEIGHT * (index + frame.topRows()) + rowOffsetY(style, animated, frame.now);
        if (style.alternatingRows() && (index & 1) == 0)
            PanelStyle.rounded(cellX, rowY, cellX + frame.tableWidth, rowY + ROW_HEIGHT, 0, ROW_STRIPE);
        String status = ColumnLayout.status(row.stats);
        int[] span = status == null ? null : ColumnLayout.statusSpan(frame.columns, row.stats);
        for (int c = 0; c < frame.columns.size(); c++) {
            String column = frame.columns.get(c);
            int width = frame.widths[c];
            if (span != null && c >= span[0] && c <= span[1]) {
                if (c == span[0]) {
                    int spanWidth = 0;
                    for (int k = span[0]; k <= span[1]; k++) spanWidth += frame.widths[k];
                    FontText.draw(status, cellX + Math.max(0, (spanWidth - FontText.width(status)) / 2), rowY + 2);
                }
            } else if (span == null || row.stats.status() != StatsView.Status.ERROR
                || !ColumnLayout.isStatistic(column)) {
                drawCell(mc, style, column, c, row, cellX, rowY, width);
            }
            cellX += width;
        }
    }

    private void drawCell(Minecraft mc, TableStyle style, String column, int index, Row row,
                          int x, int y, int width) {
        if (column.equals("Head")) {
            PlayerInfo info = row.info != null ? row.info : TeamTracker.playerInfo(mc, row.name);
            if (info != null) drawHead(mc, info, x + 5, y + 2);
        } else if (style.loadingSkeleton() && ColumnLayout.isStatistic(column)
            && (row.stats == null || row.stats.status() == StatsView.Status.LOADING)) {
            drawLoadingCell(x, y, width, index);
        } else if (ColumnLayout.isName(column)) {
            drawName(column, row, x, y, width);
        } else {
            String value = cell(mc, column, row.name, row);
            FontText.draw(value, textX(column, value, x, width), y + 2);
        }
    }

    private void drawName(String column, Row row, int x, int y, int width) {
        String name = displayName.apply(row.name);
        boolean badge = ClientBadge.visible(row.info);
        int nameEnd = x + NAME_INSET + FontText.width(name);
        FontText.draw(name, x + NAME_INSET, y + 2);
        if (column.equals("Dynamic name box")) {
            String secondary = secondaryName.apply(row.name);
            int secondaryX = x + width - Math.max(4, columnPadding() / 2) - FontText.width(secondary);
            if (!secondary.isEmpty() && secondaryX >= nameEnd + (badge ? BADGE_WIDTH : 0) + 5)
                FontText.draw(secondary, secondaryX, y + 2);
        }
        if (badge) ClientBadge.draw(nameEnd + 2, y + 3);
    }

    private static String cell(Minecraft mc, String column, String name, Row row) {
        String health = null;
        if (column.equals("HP")) {
            String value = health(mc, row.name);
            health = "§7" + (value == null ? "?" : value);
        }
        return ColumnLayout.cell(column, name, row.stats, row.ping, health);
    }

    static String health(Minecraft mc, String name) {
        if (mc.world == null) return null;
        Scoreboard board = mc.world.getScoreboard();
        ScoreboardObjective objective = board.getDisplayObjective(2);
        if (objective != null) {
            String label = objective.getDisplayName().toLowerCase(Locale.ROOT);
            if ((objective.getRenderType().toString().equalsIgnoreCase("HEARTS")
                || label.contains("health") || label.contains("hp") || label.contains("heart"))
                && board.hasScore(name, objective)) return Integer.toString(board.getScore(name, objective).get());
        }
        PlayerEntity player = mc.world.getPlayer(name);
        return player == null ? null : Integer.toString(Math.round(player.getHealth()));
    }

    private static int textX(String column, String value, int x, int width) {
        return ColumnLayout.isName(column) ? x + NAME_INSET
            : x + Math.max(0, (width - FontText.width(value)) / 2);
    }

    private static int columnPadding() {
        return 5 + Math.max(0, Math.min(16, ChuStatsuConfig.columnSpacing));
    }

    private static void ensureStatusWidth(List<String> columns, int[] widths, StatsView view) {
        String status = ColumnLayout.status(view);
        int[] span = status == null ? null : ColumnLayout.statusSpan(columns, view);
        if (span == null) return;
        int available = 0;
        for (int i = span[0]; i <= span[1]; i++) available += widths[i];
        widths[span[1]] += Math.max(0, FontText.width(status) + 8 - available);
    }

    private static String title() {
        String[] modes = {"Overall", "Solo", "Doubles", "Quads"};
        String[] periods = {"Lifetime", "Weekly", "Monthly", "Yearly"};
        String mode = modes[Math.max(0, Math.min(modes.length - 1, ChuStatsuConfig.mode))];
        String period = periods[Math.max(0, Math.min(periods.length - 1, ChuStatsuConfig.period))];
        return "Chustatsu §7• §f" + mode + " §7/ §f" + period;
    }

    private static void drawHead(Minecraft mc, PlayerInfo info, int x, int y) {
        try {
            mc.getTextureManager().bind(info.getSkinTexture());
            GL11.glColor4f(1f, 1f, 1f, 1f);
            GuiElement.drawTexture(x, y, 8f, 8f, 8, 8, 64f, 64f);
            if (ChuStatsuConfig.threeDimensionalHeads) {
                GL11.glPushMatrix();
                try {
                    GL11.glTranslatef(-0.5f, -0.5f, 0f);
                    GuiElement.drawTexture(x, y, 40f, 8f, 8, 8, 9, 9, 64f, 64f);
                } finally {
                    GL11.glPopMatrix();
                }
            } else {
                GuiElement.drawTexture(x, y, 40f, 8f, 8, 8, 64f, 64f);
            }
        } catch (RuntimeException ignored) {
            // A missing skin should not hide the rest of the table.
        }
    }

    private static void drawLoadingCell(int x, int y, int width, int index) {
        int usable = Math.max(3, width - 12);
        float fraction = switch (index % 3) { case 0 -> .62f; case 1 -> .78f; default -> .48f; };
        int fill = Math.max(3, Math.round(usable * fraction));
        double wave = ChuStatsuConfig.lowPerformanceMode ? .5
            : .5 + .5 * Math.sin(System.nanoTime() / 180_000_000.0);
        int alpha = 30 + (int) (wave * 28);
        float left = x + (width - fill) / 2f;
        PanelStyle.rounded(left, y + 3.5f, left + fill, y + 7.5f, 2, (alpha << 24) | 0xAEB5BF);
    }

    /** Draws column dividers with gaps where a row's status text spans several columns. */
    private static void drawDividers(Frame frame, int x, int y) {
        int top = y + (frame.header ? ROW_HEIGHT : 0);
        int rowTop = y + ROW_HEIGHT * frame.topRows();
        int bottom = y + frame.tableHeight();
        int[][] spans = new int[frame.rows.size()][];
        for (int i = 0; i < spans.length; i++) {
            StatsView view = frame.rows.get(i).stats;
            spans[i] = ColumnLayout.status(view) == null ? null : ColumnLayout.statusSpan(frame.columns, view);
        }
        int at = x;
        for (int c = 0; c + 1 < frame.widths.length; c++) {
            at += frame.widths[c];
            int cursor = top;
            for (int row = 0; row < spans.length; row++) {
                int[] span = spans[row];
                if (span == null || c < span[0] || c >= span[1]) continue;
                int cut = rowTop + row * ROW_HEIGHT;
                if (cut > cursor) drawDivider(at, cursor, cut);
                cursor = cut + ROW_HEIGHT;
            }
            if (cursor < bottom) drawDivider(at, cursor, bottom);
        }
    }

    private static void drawDivider(int at, int top, int bottom) {
        if (ChuStatsuConfig.separatorShadows)
            GuiElement.fill(at - 1, top + 1, at, bottom, 0x50000000);
        GuiElement.fill(at - 2, top, at - 1, bottom, DIVIDER_COLOR);
    }

    private static void beginClip(Minecraft mc, Window window, int left, int top,
                                  int width, int height, float scale) {
        float px = mc.width / (float) window.getScaledWidth();
        float py = mc.height / (float) window.getScaledHeight();
        int sx = Math.round(left * px);
        int sy = Math.round(mc.height - (top + height * scale) * py);
        int sw = Math.max(1, Math.round(width * scale * px));
        int sh = Math.max(1, Math.round(height * scale * py));
        GL11.glPushAttrib(GL11.GL_SCISSOR_BIT | GL11.GL_ENABLE_BIT);
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(sx, sy, sw, sh);
    }

    private int rowOffsetX(TableStyle style, TableLayoutMotion.Display<Row> row, long now) {
        if (ChuStatsuConfig.lowPerformanceMode) return 0;
        int mode = row.leaving() ? style.exitAnimation() : style.entryAnimation();
        float amount = travel(style, row, now);
        return Math.round(mode == 1 ? -amount : mode == 2 ? amount : 0);
    }

    private int rowOffsetY(TableStyle style, TableLayoutMotion.Display<Row> row, long now) {
        if (ChuStatsuConfig.lowPerformanceMode) return 0;
        int mode = row.leaving() ? style.exitAnimation() : style.entryAnimation();
        float offset = mode == 3 ? travel(style, row, now) : 0f;
        if (!row.leaving()) offset += ROW_HEIGHT * layout.move(row.key(), now, style.resizeDuration());
        return Math.round(offset);
    }

    private float travel(TableStyle style, TableLayoutMotion.Display<Row> row, long now) {
        return 18f * (row.leaving() ? layout.exit(row.key(), now, style.exitDuration())
            : 1f - layout.entry(row.key(), now, style.entryDuration()));
    }

    private static int animation(TableStyle style, boolean show) {
        return show ? style.showAnimation() : style.hideAnimation();
    }

    private static void applyMotion(TableMotion.Pose pose, int x, int y, int width, int height) {
        GL11.glTranslatef(0, pose.y(), 0);
        if (pose.scale() == 1f) return;
        float cx = x + width / 2f;
        float cy = y + height / 2f;
        GL11.glTranslatef(cx, cy, 0);
        GL11.glScalef(pose.scale(), pose.scale(), 1f);
        GL11.glTranslatef(-cx, -cy, 0);
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }
}
