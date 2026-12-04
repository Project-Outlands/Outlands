package net.minecraftforge.client.render.shim;

import net.minecraftforge.client.render.state.backend.FrameStates;
import net.minecraftforge.client.render.vertex.FrameDraws;

/**
 * What GL is reading from and drawing into, by the framebuffer name the caller used.
 *
 * <p><b>Why this is not inside the facade.</b> Two entry points answer {@code glBindFramebuffer}: the shim's own, for a
 * mod that calls {@code GL30.glBindFramebuffer}, and vanilla's {@code OpenGlHelper.glBindFramebuffer}, for a mod that
 * goes through the helper the game itself uses. OpenBlocks' sky block blitter does the second, so a binding that only
 * the facade understood was a binding that never happened - the log said "a framebuffer the mod created has no render
 * target here" once and the blit read whatever was bound before.</p>
 *
 * <p><b>What the names are here.</b> A {@code Framebuffer} whose attachments this renderer owns has no GL framebuffer
 * object, so its name is its colour attachment's texture handle, and 0 is the window - GL's own name for the default
 * framebuffer. {@code TargetBind} resolves the handle the same way a sampled texture is resolved.</p>
 *
 * <p><b>Read and draw are separate</b> because GL keeps them separate and a blit needs both: the usual shape is
 * {@code bind(READ, a); bind(DRAW, b); blit(...)}. Only the draw side moves where the frame paints.</p>
 */
public final class FramebufferBinds {

    private static final int GL_READ_FRAMEBUFFER = 36008;
    private static final int GL_DRAW_FRAMEBUFFER = 36009;
    private static final int GL_FRAMEBUFFER = 36160;

    private static int read;
    private static int draw;

    /**
     * The next name for a framebuffer that has no render target.
     *
     * <p>GL's names are unsigned, so a negative one is not a name GL would ever hand out - which is the point: a
     * framebuffer a mod creates itself has no attachments here, and the name it gets must not be the one that means
     * "the window". Returning 0 for it meant that a mod which bound its own framebuffer drew into the window, and
     * the picture it got was the game's, not its own.</p>
     *
     * <p>GL's own answer to a framebuffer with no attachment is that it is incomplete, and a draw into an incomplete
     * framebuffer is discarded. The backend does the same with these names: the draws are dropped until the next
     * binding, so the mod's render pass leaves nothing behind - on the window or anywhere else.</p>
     */
    private static int nextVoidFramebuffer = -2;

    private FramebufferBinds() {}

    /**
     * A name for a framebuffer that has no render target, and whose draws are discarded.
     *
     * <p>Shared with vanilla's {@code OpenGlHelper}, which creates framebuffers the same way a mod does.</p>
     */
    public static int voidFramebuffer() {
        return nextVoidFramebuffer--;
    }

    /** The framebuffer a blit reads from, as last bound. */
    public static int read() {
        return read;
    }

    /** The framebuffer a blit writes to, as last bound. */
    public static int draw() {
        return draw;
    }

    /**
     * Tells this what a binding that was recorded elsewhere has just done.
     *
     * <p><b>Why this must be called.</b> A mod's own {@code Framebuffer} binds through the patched
     * {@code Framebuffer.bindFramebuffer}, which records the switch itself and never comes through {@link #bind}. This
     * class then still believed the window was bound, so the restore that Betweenlands' {@code FramebufferStack.pop}
     * issued looked like a bind to the framebuffer already bound and was dropped as a no-op - and the rift's own
     * framebuffer stayed the target of every draw that followed, including the ones that sample it.</p>
     */
    public static void recorded(int framebuffer) {
        read = framebuffer;
        draw = framebuffer;
    }

    /**
     * Records one {@code glBindFramebuffer}.
     *
     * <p>Called on the render thread, from either entry point. A change to the draw side is an operation in the frame:
     * the backend has to end the rendering instance it is in and open one over the new target, in this position in the
     * sequence.</p>
     */
    public static void bind(int target, int framebuffer) {
        if (framebuffer == -1) {
            // The one negative name GL has a meaning for: -1 is what a Framebuffer carries before anything created
            // it, and a mod that binds an object it never created would otherwise record a target that cannot resolve
            // and take the frame down. The names handed out by voidFramebuffer() are below this one, so they are not
            // caught here - a binding of one is recorded, and the backend discards the draws into it.
            FrameStates.reportSkippedOnce("glBindFramebuffer(-1)",
                    "a framebuffer name of -1 is not one GL assigns; the binding is ignored rather than recorded as a"
                            + " target that cannot exist");
            return;
        }
        if (target == GL_READ_FRAMEBUFFER || target == GL_FRAMEBUFFER) {
            read = framebuffer;
        }
        if (target == GL_DRAW_FRAMEBUFFER || target == GL_FRAMEBUFFER) {
            int previous = draw;
            if (draw == framebuffer) {
                // GL would accept this and change nothing; recording it would end and reopen an instance over the same
                // attachments, which is a full load for nothing.
                return;
            }
            draw = framebuffer;
            net.minecraftforge.client.render.vulkan.FrameDump.note("bind framebuffer " + framebuffer
                    + " (was " + previous + ", target 0x" + Integer.toHexString(target) + ")");
            // No viewport: binding a framebuffer does not move it, and the size a TargetBind carries is only for that.
            if (!FrameDraws.recordTargetBind(framebuffer, 0, 0, false)) {
                FrameStates.reportSkippedOnce("glBindFramebuffer",
                        "there is no frame collecting, so a framebuffer binding outside it has nowhere to go");
            }
        }
    }

    /**
     * Records one {@code glBlitFramebuffer} between the framebuffers last bound.
     *
     * @return {@code false} when nothing is collecting, which means there is no frame to blit inside
     */
    public static boolean blit(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1,
                               int mask, int filter) {
        if ((mask & ~0x4000) != 0) {
            // GL_COLOR_BUFFER_BIT is 0x4000; anything else is depth or stencil, and only colour is transferred.
            FrameStates.reportSkippedOnce("glBlitFramebuffer(mask)",
                    "depth and stencil blits are not implemented, so only the colour part is copied: a caller that"
                            + " asked for the depth buffer as well gets the picture without it");
        }
        return FrameDraws.recordBlit(read, draw, srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, filter);
    }
}
