package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * A pass: where it draws, what it does to each attachment first, and when in the frame it happens.
 *
 * <p><b>A null target means "wherever I am called from".</b> That is the ordinary case and it has to be expressible:
 * a mod drawing a beam in the world is drawing into the game's own framebuffer, at the moment its callback runs, and
 * making it create a target first would be asking it to know the frame's structure in order to do something that
 * already lands in the right place. A pass with no target therefore says nothing about attachment contents - it does
 * not own them - and its {@code ops} must be empty.</p>
 *
 * <p><b>A named target is owned, and owning it means saying what happens to every attachment.</b> Each attachment of
 * the target gets exactly one op, {@code CLEAR} or {@code KEEP}, and an op may only name an attachment of that
 * target. A missing op would leave an attachment's contents to whatever the last pass left, and an op naming a
 * texture that is not attached would clear a buffer the mod did not mean to touch - both are pictures that are wrong
 * rather than absent, so both are refused here, where the mod's own stack frame is still on the trace.</p>
 *
 * <p><b>{@code anchor} is for the rare thing that has to land at a fixed point.</b> A draw recorded from a mod's own
 * callback already happens at the right moment - the frame is replayed in the order it was recorded - so an anchor is
 * only needed by something the API itself has to run (a post chain that must see the finished world), or by a mod that
 * must be between two vanilla phases. {@code null} means "wherever I am being called from", which is the normal
 * case.</p>
 *
 * <p><b>An anchored pass runs at its anchor, not at the call.</b> Three things follow, and a backend has to honour all
 * three or the picture is wrong rather than missing:</p>
 *
 * <ol>
 *   <li><b>Its draws are kept with their values frozen at the moment they were issued.</b> The pass reads its
 *       uniforms when it runs, which is later, and a mod is free to keep writing to the {@link Uniforms} it handed
 *       over - reusing one set of values for several draws is the ordinary way to use it.</li>
 *   <li><b>A capture that belongs to the pass happens where the pass runs</b>, so
 *       {@link RenderApi#captureScene(Pass, SceneSource, Texture)} names the pass. The pass-less form keeps meaning
 *       the frame as it stands when it is called.</li>
 *   <li><b>The pass belongs to the frame it was created in.</b> Drawing into one whose frame has already been
 *       replayed is refused rather than drawn a frame late.</li>
 * </ol>
 *
 * <p>The anchor names a position between two of the frame's stages: {@code before:<stage>} or {@code after:<stage>},
 * with the stage names {@code RenderStages} defines, plus {@code before:present} for the end of the frame. A stage
 * that produced nothing in a frame still has its position, so <b>an anchored pass runs exactly once per frame</b> -
 * a pass that silently never runs is the one failure nobody can diagnose from a picture. A pass created after its
 * anchor has already fired in this frame is refused: the position it names is gone.</p>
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

    /** A pass that draws where it is called, into whatever the frame is rendering into at that moment. */
    public static PassDesc current() {
        return new PassDesc(null, List.of(), null);
    }

    /**
     * The pass that clears one colour attachment, and the depth to {@code 1.0} when a depth texture is named - keeping
     * every other attachment of the target.
     *
     * @param target the target the pass owns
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

    /** The same, with an anchor. */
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
