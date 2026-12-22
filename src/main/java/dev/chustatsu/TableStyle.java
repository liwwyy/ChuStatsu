package dev.chustatsu;

/** One frame's snapshot of the settings that differ between the HUD and TAB tables. */
record TableStyle(int insetX, int insetY, boolean glass, int opacity,
                  boolean alternatingRows, boolean columnDividers, boolean loadingSkeleton,
                  int showAnimation, int showDuration, int hideAnimation, int hideDuration,
                  int entryAnimation, int entryDuration, int exitAnimation, int exitDuration,
                  int resizeDuration) {
    static TableStyle hud() {
        return new TableStyle(6, 3, ChuStatsuConfig.hudGlass, ChuStatsuConfig.hudBackgroundOpacity,
            ChuStatsuConfig.hudAlternatingRows, ChuStatsuConfig.hudColumnDividers, ChuStatsuConfig.hudLoadingSkeleton,
            ChuStatsuConfig.hudShowAnimation, ChuStatsuConfig.hudShowDuration,
            ChuStatsuConfig.hudHideAnimation, ChuStatsuConfig.hudHideDuration,
            ChuStatsuConfig.hudEntryAnimation, ChuStatsuConfig.hudEntryDuration,
            ChuStatsuConfig.hudExitAnimation, ChuStatsuConfig.hudExitDuration,
            ChuStatsuConfig.lowPerformanceMode ? 0 : ChuStatsuConfig.hudResizeDuration);
    }

    static TableStyle tab() {
        return new TableStyle(7, 4, ChuStatsuConfig.tabGlass, ChuStatsuConfig.tabBackgroundOpacity,
            ChuStatsuConfig.tabAlternatingRows, ChuStatsuConfig.tabColumnDividers, ChuStatsuConfig.tabLoadingSkeleton,
            ChuStatsuConfig.tabShowAnimation, ChuStatsuConfig.tabShowDuration,
            ChuStatsuConfig.tabHideAnimation, ChuStatsuConfig.tabHideDuration,
            ChuStatsuConfig.tabEntryAnimation, ChuStatsuConfig.tabEntryDuration,
            ChuStatsuConfig.tabExitAnimation, ChuStatsuConfig.tabExitDuration,
            ChuStatsuConfig.lowPerformanceMode ? 0 : ChuStatsuConfig.tabResizeDuration);
    }
}
