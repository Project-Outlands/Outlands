package net.minecraftforge.client.render.font;

/** Optional metrics in unscaled GUI pixels. Descent is positive below the baseline. */
public interface PreciseFontRenderer {
    float getStringWidthFloat(String text);

    default float getCharWidthFloat(int codePoint) {
        return getStringWidthFloat(Character.toString(codePoint));
    }

    float getLineHeight();
    float getAscent();
    default float getDescent() { return getLineHeight() - getAscent(); }
}
