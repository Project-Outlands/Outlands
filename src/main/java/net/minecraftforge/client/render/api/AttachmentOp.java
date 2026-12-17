package net.minecraftforge.client.render.api;

import java.util.Arrays;

/**
 * What one pass does with one attachment before it draws.
 *
 * <p><b>Why this is not on the texture.</b> The same texture can be cleared in one pass and kept in another, and a
 * target shared between passes would otherwise have to be recreated to change its mind. Content belongs to the
 * binding, which is what this record is.</p>
 */
public record AttachmentOp(Texture target, Content content, float[] clearValue) {

    public AttachmentOp {
        if (target == null || content == null) {
            throw new IllegalArgumentException("an attachment op needs a target and a content");
        }
        if (content == Content.CLEAR) {
            if (clearValue == null || clearValue.length != 4) {
                throw new IllegalArgumentException("clearing needs four channels of value, got "
                        + (clearValue == null ? "none" : clearValue.length));
            }
            clearValue = clearValue.clone();
        } else {
            clearValue = null;
        }
    }

    @Override
    public float[] clearValue() {
        return clearValue == null ? null : clearValue.clone();
    }

    /** Clear to a colour. */
    public static AttachmentOp clear(Texture target, float r, float g, float b, float a) {
        return new AttachmentOp(target, Content.CLEAR, new float[] {r, g, b, a});
    }

    /** Keep whatever is there. */
    public static AttachmentOp keep(Texture target) {
        return new AttachmentOp(target, Content.KEEP, null);
    }

    /** Clears to {@code value} on every channel, which is how depth ones are usually written. */
    public static AttachmentOp clearTo(Texture target, float value) {
        return clear(target, value, value, value, value);
    }

    @Override
    public String toString() {
        return "AttachmentOp[" + target + ", " + content
                + (clearValue == null ? "" : ", " + Arrays.toString(clearValue)) + "]";
    }
}
