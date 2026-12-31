package com.magpie.android;

/** Android-independent bounds calculations for controls and bottom sheets. */
final class UiBounds {
    private UiBounds() { }

    /** Keep the whole track (and thumb, scaled with it) inside the content box. */
    static float trackScale(float width, float height, float trackWidth, float trackHeight) {
        if (width <= 0 || height <= 0 || trackWidth <= 0 || trackHeight <= 0) return 0f;
        return Math.min(1f, Math.min(width / trackWidth, height / trackHeight));
    }

    /** 横排取最高按钮，竖排累加；各按钮的高度已经包含上下外边距。 */
    static int includeButton(int height, int buttonHeight, boolean stacked) {
        return stacked ? height + buttonHeight : Math.max(height, buttonHeight);
    }

    /** The sheet includes its navigation padding; the keyboard is outside it. */
    static int sheetHeight(int windowHeight, int safeTop, int keyboardBottom, int topGap) {
        int visible = Math.max(0, windowHeight - Math.max(0, keyboardBottom));
        int available = Math.max(0, visible - Math.max(0, safeTop) - Math.max(0, topGap));
        return Math.min((int) (visible * 0.88f), available);
    }
}
