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
