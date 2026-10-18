package dev.chustatsu;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import org.polyfrost.oneconfig.api.hud.v1.Section;

public final class TabPositionTest {
    @Test
    public void migratesOnlyTheUninitializedLeftAnchoredDefault() {
        assertTrue(StatsController.shouldCenterNewTab(Section.TopLeft, 0f, 8f, 26f));
        assertFalse(StatsController.shouldCenterNewTab(Section.TopLeft, 960f, 8f, 26f));
        assertFalse(StatsController.shouldCenterNewTab(Section.TopLeft, 0f, 40f, 26f));
        assertFalse(StatsController.shouldCenterNewTab(Section.TopLeft, 0f, 8f, 50f));
        assertFalse(StatsController.shouldCenterNewTab(Section.TopCenter, 0f, 85f, 26f));
    }

    @Test
    public void initializesAtTheCenterOfOneConfigsLayoutAndVanillaTopMargin() {
        // OneConfig can still use its 960px startup layout while Minecraft uses a 480px GUI.
        // Giving it a Minecraft-centered X would save a left anchor instead of a centered one.
        var position = StatsController.defaultTabPosition(960f, 260f);
        assertEquals(350f, position.x(), .001f);
        assertEquals(0f, position.x() + 260f / 2f - 960f / 2f, .001f);
        assertEquals(10f, position.y(), .001f);

        // When the window becomes 480px wide, the saved center offset remains zero.
        int contentX = StatsController.centeredTabX(480, 300, 1f);
        assertEquals(240f, contentX - 7 + (300 + 14) / 2f, .5f);
    }

    @Test
    public void defaultPositionIncludesTheScaledPanelWidthWithoutClampingItsCenter() {
        var position = StatsController.defaultTabPosition(480f, 390f);
        assertEquals(45f, position.x(), .001f);
        // A table wider than a small window should overflow equally on both sides.
        position = StatsController.defaultTabPosition(200f, 260f);
        assertEquals(-30f, position.x(), .001f);
    }

    @Test
    public void centersTheScaledOuterPanel() {
        assertEquals(167, StatsController.centeredTabX(480, 147, 1f));
        assertEquals(126, StatsController.centeredTabX(480, 147, 1.5f));
    }
}
