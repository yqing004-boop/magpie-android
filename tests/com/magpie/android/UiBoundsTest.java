package com.magpie.android;

/** Run with javac/java; no Android runtime or external test dependency required. */
public final class UiBoundsTest {
    private static int cases;

    private static void check(boolean condition, String message) {
        cases++;
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        float[] densities = {1f, 1.5f, 2f, 2.75f, 3f, 3.5f, 4f};
        float[] modes = {.85f, .88f, 1f, 1.12f, 1.3f};
        int[][] constraints = {{40, 24}, {44, 26}, {46, 27}, {48, 29}, {32, 18}, {1, 1}};
        for (float density : densities) for (float mode : modes) {
            float unit = density * mode;
            float idealW = Math.round(46 * unit), idealH = Math.round(27 * unit);
            float margin = Math.round(unit);
            for (int[] size : constraints) {
                float width = Math.round(size[0] * unit), height = Math.round(size[1] * unit);
                float scale = UiBounds.trackScale(width - 2 * margin, height - 2 * margin,
                        idealW, idealH);
                check(scale >= 0f && scale <= 1f, "invalid scale");
                if (width <= 2 * margin || height <= 2 * margin) {
                    check(scale == 0, "invalid content box");
                    continue;
                }
                check(scale > 0, "track collapsed");
                float left = width - margin - idealW * scale;
                float top = (height - idealH * scale) / 2f;
                check(left >= 0 && top >= 0, "track crosses top/left");
                check(left + idealW * scale <= width && top + idealH * scale <= height,
                        "track crosses bottom/right");
                float radius = Math.round(21 * unit) * scale / 2f;
                float inset = Math.round(3 * unit) * scale;
                // Endpoint thumb circles must stay within the view at every density.
                check(left + inset >= 0 && left + idealW * scale - inset <= width,
                        "thumb crosses horizontal edge");
                check(top + idealH * scale / 2f - radius >= 0,
                        "thumb crosses vertical edge");
            }
        }
        for (int height : new int[]{240, 360, 480, 640, 800, 1080, 2400}) {
            for (int top : new int[]{0, 24, 48, 96, 140}) {
                for (int keyboard : new int[]{0, 120, 240, height}) {
                    int actual = UiBounds.sheetHeight(height, top, keyboard, 16);
                    int available = Math.max(0, height - keyboard - top - 16);
                    check(actual >= 0 && actual <= available, "sheet crosses safe top");
                    check(actual <= (int) (Math.max(0, height - keyboard) * .88f),
                            "sheet exceeds visible window cap");
                }
            }
        }
        check(UiBounds.trackScale(0, 20, 46, 27) == 0, "zero width");
        check(UiBounds.sheetHeight(0, 24, 0, 8) == 0, "zero window");
        check(UiBounds.trackScale(46, 27, 46, 27) == 1, "natural track size");
        check(UiBounds.trackScale(42, 24, 46, 27) == 24f / 27, "edit track fit");
        check(UiBounds.sheetHeight(800, 24, 0, 16) == 704, "portrait height");
        check(UiBounds.sheetHeight(360, 64, 0, 16) == 280, "landscape cutout");
        check(UiBounds.sheetHeight(800, 24, 300, 16) == 440, "keyboard height");
        for (int h : new int[]{42, 48, 60, 82}) {
            int row = UiBounds.includeButton(0, 42 + 8, false);
            check(UiBounds.includeButton(row, h + 8, false) + 6 + 16 == h + 30, "row height");
            check(UiBounds.includeButton(h + 8, row, false) == h + 8, "row order");
            check(UiBounds.includeButton(row, h + 8, true) + 6 + 16 == h + 80, "stack height");
        }
        System.out.println("UiBounds: " + cases + " checks passed");
    }
}
