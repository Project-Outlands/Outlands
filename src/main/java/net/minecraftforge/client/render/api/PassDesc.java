package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * A pass: where it draws, what it does to each attachment first, and when in the frame it happens.
 *
 * <p>A null target borrows the actual target and viewport at execution, including an enclosing offscreen
 * target. Its attachment operations must be empty. A named target instead requires exactly one {@link Content#CLEAR}
 * or {@link Content#KEEP} per attachment, matched by identity. Entering the target applies earlier uploads before
 * those operations and then the draws. A clear ignores the enclosing scissor and write masks; a depth clear
 * also resets stencil to zero when present. KEEP preserves content, but does not initialize unwritten pixels.</p>
 *
 * <p>A null anchor means ordinary ordered drawing. Otherwise the pass executes once at the named engine
 * boundary in the same frame, in registration order among passes at that boundary. Its target switch, attachment
 * operations and any {@link RenderApi#captureScene(Pass, SceneSource, Texture) capture} occur there, not while
 * recording. An absent stage can still have a logical boundary. An unknown or already passed boundary is refused.</p>
 */
public record PassDesc(@Nullable Target target, List<AttachmentOp> ops, @Nullable String anchor) {

    public PassDesc {
        ops = List.copyOf(ops);
        if (target == null && !ops.isEmpty()) {
            throw new IllegalArgumentException("a pass with no target draws into the frame's own attachments, so it"
                    + " cannot say what happens to them: " + ops.size() + " attachment op(s) name something else's"
                    + " contents");
        }
        if (target != null && ops.isEmpty()) {
            throw new IllegalArgumentException("a pass with no attachment ops has nothing to say about its contents;"
                    + " say KEEP for each attachment it does not want cleared");
        }
        for (AttachmentOp op : ops) {
            if (op == null) {
                throw new IllegalArgumentException("attachment ops must not contain null");
            }
        }
        if (target != null) {
            checkAttachments(target, ops);
        }
    }

    /** Borrows the current target and viewport without clearing them. This need not be the window. */
    public static PassDesc current() {
        return new PassDesc(null, List.of(), null);
    }

    /**
     * The pass that clears one colour attachment, and the depth to {@code 1.0} when a depth texture is named - keeping
     * every other attachment of the target.
     *
     * @param target the target the pass uses
     * @param color  one of the target's colour attachments; it must be one
     * @param depth  the target's depth attachment to clear, or {@code null} to keep it
     */
    public static PassDesc clearing(Target target, Texture color, float r, float g, float b, float a,
                                    @Nullable Texture depth) {
        TargetDesc desc = target.desc();
        if (!containsIdentity(desc.colors(), color)) {
            throw new IllegalArgumentException("the colour to clear is not an attachment of the target: it has "
                    + desc.colors().size() + " colour attachment(s)");
        }
        if (depth != null && depth != desc.depth()) {
            throw new IllegalArgumentException("the depth to clear is not the target's depth attachment");
        }
        List<AttachmentOp> ops = new ArrayList<>(desc.colors().size() + 1);
        for (Texture attachment : desc.colors()) {
            ops.add(attachment == color ? AttachmentOp.clear(attachment, r, g, b, a) : AttachmentOp.keep(attachment));
        }
        if (depth != null) {
            ops.add(AttachmentOp.clearTo(depth, 1.0F));
        } else if (desc.depth() != null) {
            ops.add(AttachmentOp.keep(desc.depth()));
        }
        return new PassDesc(target, ops, null);
    }

    /**
     * Schedules this description at a supported {@code before:<stage>} or {@code after:<stage>} boundary.
     * Anchors can be registered only once the game frame has begun. A boundary runs on the first crossing,
     * not on stage exit or after every repetition. For example,
     * {@code after:entities} normally runs when the nested block-entity batch starts; neither it nor
     * {@code after:block_entities} waits for the second entities pass after translucent terrain. A skipped stage's
     * boundaries run on the next crossing or at frame finish. Clouds have no anchors: they can draw before opaque
     * terrain or after translucent terrain and do not trigger crossings.
     * {@code after:gui} and {@code before:present} both run after the GUI (including toasts), before the final
     * framebuffer blit. There is no {@code after:present} boundary. An incidental window swap (for example
     * when toggling fullscreen) does not finish a game frame. While a boundary is being delivered, re-entering
     * a renderer that would cross a new boundary is not supported; GL refuses before consuming that crossing
     * rather than replaying the nested work later against a different target.
     */
    public PassDesc at(String anchor) {
        return new PassDesc(target, ops, anchor);
    }

    /**
     * Every attachment exactly once, and nothing else.
     *
     * <p>Attachments are objects, not values, so this compares identity: a texture that merely has the same size and
     * format as an attachment is not that attachment.</p>
     */
    private static void checkAttachments(Target target, List<AttachmentOp> ops) {
        TargetDesc desc = target.desc();
        List<Texture> colors = desc.colors();
        Texture depth = desc.depth();
        List<Texture> named = new ArrayList<>(ops.size());
        for (AttachmentOp op : ops) {
            String role = roleOf(colors, depth, op.target());
            if (role == null) {
                throw new IllegalArgumentException("an attachment op names a texture that is not an attachment of this"
                        + " pass's target: the target has " + colors.size() + " colour attachment(s) and "
                        + (depth == null ? "no depth attachment" : "a depth attachment")
                        + ", and an op may only speak about those");
            }
            if (containsIdentity(named, op.target())) {
                throw new IllegalArgumentException("two attachment ops name " + role
                        + ": each attachment gets exactly one, CLEAR or KEEP");
            }
            named.add(op.target());
        }
        for (int index = 0; index < colors.size(); index++) {
            if (!containsIdentity(named, colors.get(index))) {
                throw new IllegalArgumentException("colour attachment " + index + " has no attachment op: a pass that"
                        + " owns a target has to say CLEAR or KEEP for every attachment");
            }
        }
        if (depth != null && !containsIdentity(named, depth)) {
            throw new IllegalArgumentException("the depth attachment has no attachment op: a pass that owns a target"
                    + " has to say CLEAR or KEEP for every attachment");
        }
    }

    private static String roleOf(List<Texture> colors, @Nullable Texture depth, Texture texture) {
        for (int index = 0; index < colors.size(); index++) {
            if (colors.get(index) == texture) {
                return "colour attachment " + index;
            }
        }
        return depth == texture ? "the depth attachment" : null;
    }

    private static boolean containsIdentity(List<Texture> textures, Texture texture) {
        for (Texture candidate : textures) {
            if (candidate == texture) {
                return true;
            }
        }
        return false;
    }
}
