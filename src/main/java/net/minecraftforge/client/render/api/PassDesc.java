package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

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
 * a pass that silently never runs is the one failure nobody can diagnose from a picture.</p>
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
    }

    /** A pass that draws where it is called, into whatever the frame is rendering into at that moment. */
    public static PassDesc current() {
        return new PassDesc(null, List.of(), null);
    }

    /** The pass that clears one colour attachment and keeps its depth, which is what most effects want. */
    public static PassDesc clearing(Target target, Texture color, float r, float g, float b, float a,
                                    @Nullable Texture depth) {
        List<AttachmentOp> ops = new java.util.ArrayList<>(2);
        ops.add(AttachmentOp.clear(color, r, g, b, a));
        if (depth != null) {
            ops.add(AttachmentOp.clearTo(depth, 1.0F));
        }
        return new PassDesc(target, ops, null);
    }

    /** The same, with an anchor. */
    public PassDesc at(String anchor) {
        return new PassDesc(target, ops, anchor);
    }
}
