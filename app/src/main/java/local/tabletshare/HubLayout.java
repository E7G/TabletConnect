// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

/** Widths in dp after system insets. Use the host's actual available space, not display metrics. */
final class HubLayout {
    private HubLayout() {}

    static boolean rail(float width, float height, float scale) {
        return width >= 760 && width > height && height >= 340 && scale <= 1.35f;
    }

    // Exclude rail and page margins before calling. Allow four Han characters in
    // each of three actions, plus spacing. Never shrink controls to fit a column.
    static int columns(float width, float scale, int count) {
        float minCard = Math.max(288f, 80f + 3 * 60f * scale);
        if (count >= 3 && width >= minCard * 3 + 20) return 3;
        if (count >= 2 && width >= minCard * 2 + 10) return 2;
        return 1;
    }

    static boolean pairedActions(float available, float scale) {
        return available >= 2 * (140f + 112f * Math.max(1f, scale)) + 10;
    }
}
