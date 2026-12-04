package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.vertex.DrawState;
import net.minecraftforge.client.render.vertex.FrameDraws;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraftforge.client.render.vertex.VertexLayout;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;

/**
 * Diagnostic: writes what a frame's draws are, where they land, and which program drew them.
 *
 * <p>It exists because "the magazine is against the right edge of the window" cannot be chased by reading code: the
 * picture says where a draw landed, and this says what the draw was. It found three faults in a row that way - a
 * missing push constant, a black lightmap coordinate, a doubled flip.</p>
 *
 * <p><b>Off unless asked for</b> ({@code -Doutlands.debug.frameDump=true}), because a picture that is wrong is rare and
 * a dump every hundred frames is not free. Bounded when it is on: a handful of frames, then it stops.</p>
 */
public final class FrameDump {

    private static final boolean ENABLED = Boolean.getBoolean("outlands.debug.frameDump");
    private static final int EVERY_FRAMES = 120;
    private static final int MAX_DUMPS = 12;

    private static int frames;
    private static int dumps;

    private FrameDump() {}

    /**
     * A file the user creates to dump the very next frame, whatever it contains and whenever it happens.
     *
     * <p>The automatic selection exists to find artifacts nobody knows how to reproduce; a question that already has a
     * moment ("shoot the mob, then look") needs the opposite, and waiting for frame 120 to come round again is how a
     * dump ends up showing the wrong second.</p>
     */
    /**
     * Set by the screenshot the player takes, consumed by the next frame the render thread records.
     *
     * <p><b>Why the screenshot and not a watched file.</b> A dump is worth taking at the moment the player notices
     * something, and pressing F2 is that moment: it is the one action a player takes <em>because</em> the picture is
     * wrong, it needs no file juggling, and it costs the renderer nothing when nobody presses it. The version this
     * replaces polled for a file in {@code logs/} on every frame, which is a {@code stat} in the production render
     * loop for a diagnostic nobody may ever arm.</p>
     */
    private static final java.util.concurrent.atomic.AtomicBoolean ARMED =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final int MAX_ARMED = 8;
    private static int armed;
    /**
     * Frames still to dump back to back, once one is asked for.
     *
     * <p>A fault that alternates between frames cannot be explained by one frame: the question is what differs between
     * two neighbours, and the only way to answer it is to have both. Asking for a dump therefore takes the next few
     * frames rather than the next one.</p>
     */
    private static final int BURST = 4;
    private static int burst;
    /** Lines other parts of the replay add to the frame being written, in the order they ran. */
    private static final java.util.List<String> notes = new java.util.ArrayList<>();

    /** Whether a frame is being written, so a caller can add a line to it. */
    public static boolean active() {
        return ENABLED && burst > 0 && notes.size() < 4096;
    }

    /**
     * Asks for the frame the render thread records next, and a few after it.
     *
     * <p>Called from the screenshot path, which runs on the client thread while the render thread is between frames: a
     * flag is all the hand-over that needs, and it is read at the one place that already knows the frame's number.
     * Does nothing at all unless the diagnostic is enabled.</p>
     */
    public static void arm() {
        if (ENABLED && armed < MAX_ARMED) {
            ARMED.set(true);
        }
    }

    /** Adds one line to the frame being recorded, tagged with its number so it can be lined up with its operations. */
    /**
     * The last few state changes, kept across frames.
     *
     * <p>A frame is dumped after it is recorded, so a state that was already wrong when the frame began has no note
     * inside it - the change happened in a frame nobody wrote down. This keeps the tail of those changes so the frame
     * that inherits the damage can still say where it came from.</p>
     */
    private static final java.util.ArrayDeque<String> RECENT = new java.util.ArrayDeque<>();
    private static final int RECENT_LIMIT = 32;

    /** Records a line for the rolling log, whether or not a frame is armed: it is for the frame that comes next. */
    public static void remember(String line) {
        if (!ENABLED) {
            return;
        }
        synchronized (RECENT) {
            RECENT.addLast((frames + 1) + " " + line);
            while (RECENT.size() > RECENT_LIMIT) {
                RECENT.removeFirst();
            }
        }
    }

    public static void note(String line) {
        if (active()) {
            // The operation count at the moment the note was written. Notes are buffered and written after the frame's
            // operations, so without this a note cannot be placed between two draws - and "the colour was green when
            // this draw was recorded" versus "the colour was green earlier and something restored it" is exactly the
            // difference this number settles.
            notes.add(frames + " @" + FrameDraws.pending() + ' ' + line);
        }
    }

    /** One read-back this diagnostic asked for, waiting for its pixels. */
    private record PendingReadback(ByteBuffer buffer, int target, int frame, int opIndex) {}

    /**
     * The read-backs asked for in the frames being dumped, in the order they were recorded.
     *
     * <p>Matched by destination buffer when the pixels arrive, because they arrive after the frame's fence and in the
     * order they were recorded - a frame's own dump cannot contain them, so each is written under its own heading.</p>
     */
    private static final java.util.List<PendingReadback> pendingReadbacks = new java.util.ArrayList<>();

    /** How many target switches one dumped frame may read back; the rift alone switches twice. */
    private static final int MAX_READBACKS_PER_FRAME = 4;

    /** The texture ids that are render targets in the frame being written, so a draw sampling one can be recognised. */
    private static final java.util.Set<Integer> sampledTargets = new java.util.HashSet<>();

    /**
     * Asks for the contents of a render target at the moment a dumped frame leaves it.
     *
     * <p><b>Why this exists.</b> Betweenlands' sky rift is a chain whose every link is state: the overworld sky is
     * rendered into a framebuffer, a mask pass multiplies that framebuffer's alpha by {@code 1 - mask}, and a sphere
     * then samples the result with {@code SRC_ALPHA} blending. When the rift comes out dim, the draw list cannot say
     * which link broke - the mask's uv, the destination alpha the mask multiplied, or the texture the mask was bound
     * to all look the same from outside. Reading the alpha the framebuffer actually holds settles it, and the shape of
     * it says which link: a rift-shaped hole in a field of ones means the mask sampled correctly, a flat zero means
     * the destination alpha was never set or the mask read white, and a flat one means the mask never drew.</p>
     *
     * <p>Every switch away from a render target, not the first: the rift's framebuffer is left twice - once after its
     * first clear and once after the mask - and the second is the one that answers the question. Capped, because the
     * entity-outline chain and the main menu's blur passes switch targets too and a read-back is a full-frame copy.</p>
     */
    private static void insertTargetReadbacks(List<FrameDraws.Operation> ops) {
        int target = 0;
        int width = 0;
        int height = 0;
        // The window's size, which a bind to it does not always carry: the game binds it with (0, 0) whenever it
        // means "the size it already is", and a read-back sized from that would ask for nothing.
        int windowWidth = 0;
        int windowHeight = 0;
        int inserted = 0;
        // A draw that samples a render target, and whether the one before this op was one: the read-back that says
        // what such a draw put on the window belongs at the end of that run, before whatever is drawn over it.
        boolean samplingRun = false;
        for (int i = 0; i < ops.size() && inserted < MAX_READBACKS_PER_FRAME
                && pendingReadbacks.size() < 2 * MAX_READBACKS_PER_FRAME; i++) {
            FrameDraws.Operation at = ops.get(i);
            if (at instanceof FrameDraws.Draw draw && target == 0
                    && sampledTargets.contains(draw.state().texture())) {
                samplingRun = true;
                continue;
            }
            if (samplingRun && !(at instanceof FrameDraws.TargetBind)) {
                samplingRun = false;
                if (windowWidth > 0 && windowHeight > 0) {
                    ByteBuffer buffer = ByteBuffer.allocateDirect(windowWidth * windowHeight * 4)
                            .order(ByteOrder.nativeOrder());
                    pendingReadbacks.add(new PendingReadback(buffer, 0, frames, i));
                    ops.add(i, new FrameDraws.ReadPixels(0, 0, windowWidth, windowHeight, 6408, 5121, buffer));
                    inserted++;
                    i++;
                }
                continue;
            }
            if (!(at instanceof FrameDraws.TargetBind bind)) {
                continue;
            }
            if (target != 0 && bind.target() != target && width > 0 && height > 0) {
                ByteBuffer buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
                pendingReadbacks.add(new PendingReadback(buffer, target, frames, i));
                // GL_RGBA + GL_UNSIGNED_BYTE, which FramebufferPixels writes bottom row first - GL's own order, so the
                // map printed below is flipped back to read top-down.
                ops.add(i, new FrameDraws.ReadPixels(0, 0, width, height, 6408, 5121, buffer));
                inserted++;
                i++;
            }
            target = bind.target();
            width = bind.width();
            height = bind.height();
            if (bind.target() == 0 && bind.width() > 0 && bind.height() > 0) {
                windowWidth = bind.width();
                windowHeight = bind.height();
            }
        }
    }

    /**
     * The pixels of a read-back this diagnostic asked for, once they have arrived.
     *
     * <p>Called from the texture cache when a frame's pending reads are filled, which is after that frame's fence.
     * Anything that is not one of this diagnostic's own buffers is ignored.</p>
     */
    public static void onReadback(ByteBuffer destination, int width, int height) {
        if (!ENABLED || destination == null || width <= 0 || height <= 0) {
            return;
        }
        PendingReadback pending = null;
        for (int i = 0; i < pendingReadbacks.size(); i++) {
            if (pendingReadbacks.get(i).buffer() == destination) {
                pending = pendingReadbacks.remove(i);
                break;
            }
        }
        if (pending == null) {
            return;
        }
        StringBuilder out = new StringBuilder(4096);
        out.append("# readback of target ").append(pending.target()).append(" after frame ").append(pending.frame())
                .append(" (left at operation ").append(pending.opIndex()).append("): ")
                .append(width).append('x').append(height).append('\n');
        int pixels = width * height;
        int alphaMin = 255;
        int alphaMax = 0;
        long alphaSum = 0;
        long redSum = 0;
        long greenSum = 0;
        long blueSum = 0;
        int opaque = 0;
        for (int i = 0; i < pixels; i++) {
            int base = i * 4;
            int red = destination.get(base) & 0xFF;
            int green = destination.get(base + 1) & 0xFF;
            int blue = destination.get(base + 2) & 0xFF;
            int alpha = destination.get(base + 3) & 0xFF;
            alphaMin = Math.min(alphaMin, alpha);
            alphaMax = Math.max(alphaMax, alpha);
            alphaSum += alpha;
            redSum += red;
            greenSum += green;
            blueSum += blue;
            if (alpha > 127) {
                opaque++;
            }
        }
        out.append(String.format(Locale.ROOT,
                "  alpha: min=%d max=%d mean=%.2f  pixels>127: %d (%.3f%%)  rgb mean=(%.1f,%.1f,%.1f)%n",
                alphaMin, alphaMax, alphaSum / (double) pixels, opaque, 100.0 * opaque / pixels,
                redSum / (double) pixels, greenSum / (double) pixels, blueSum / (double) pixels));
        // A coarse map of the mean alpha per cell, top row first. A rift-shaped hole in a field of ones is the mask
        // working; a field of zeros is the destination alpha or the texture; a field of ones is a mask that never drew.
        int columns = 64;
        int rows = Math.max(1, Math.min(24, (int) Math.round(columns * height / (double) width)));
        out.append("  alpha map (top row first, ' '=0 .. '@'=255):\n");
        for (int row = 0; row < rows; row++) {
            out.append("   |");
            int y0 = height - 1 - (int) ((row + 1) * height / (double) rows);
            int y1 = height - 1 - (int) (row * height / (double) rows);
            for (int column = 0; column < columns; column++) {
                int x0 = (int) (column * width / (double) columns);
                int x1 = Math.max(x0 + 1, (int) ((column + 1) * width / (double) columns));
                long sum = 0;
                int count = 0;
                for (int y = Math.max(0, y0); y <= Math.min(height - 1, y1); y++) {
                    for (int x = x0; x < Math.min(width, x1); x++) {
                        sum += destination.get((y * width + x) * 4 + 3) & 0xFF;
                        count++;
                    }
                }
                double mean = count == 0 ? 0.0 : sum / (double) count;
                out.append(" .:-=+*#%@".charAt(Math.min(9, (int) (mean / 25.6))));
            }
            out.append("|\n");
        }
        int brightColumns = 64;
        int brightRows = Math.max(1, Math.min(24, (int) Math.round(brightColumns * height / (double) width)));
        out.append("  brightness map (top row first, ' '=0 .. '@'=255):\n");
        for (int row = 0; row < brightRows; row++) {
            out.append("   |");
            int y0 = height - 1 - (int) ((row + 1) * height / (double) brightRows);
            int y1 = height - 1 - (int) (row * height / (double) brightRows);
            for (int column = 0; column < brightColumns; column++) {
                int x0 = (int) (column * width / (double) brightColumns);
                int x1 = Math.max(x0 + 1, (int) ((column + 1) * width / (double) brightColumns));
                long sum = 0;
                int count = 0;
                for (int y = Math.max(0, y0); y <= Math.min(height - 1, y1); y++) {
                    for (int x = x0; x < Math.min(width, x1); x++) {
                        int base = (y * width + x) * 4;
                        sum += (destination.get(base) & 0xFF) + (destination.get(base + 1) & 0xFF)
                                + (destination.get(base + 2) & 0xFF);
                        count += 3;
                    }
                }
                double mean = count == 0 ? 0.0 : sum / (double) count;
                out.append(" .:-=+*#%@".charAt(Math.min(9, (int) (mean / 25.6))));
            }
            out.append("|\n");
        }
        try {
            Files.writeString(Path.of("logs/outlands-frame-dump.txt"), out,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void maybeDump(List<FrameDraws.Operation> ops) {
        if (!ENABLED) {
            return;
        }
        frames++;
        if (frames == 1) {
            // This run's file, not every run's: the dump appends, and a file that only grows is a file nobody opens.
            try {
                java.nio.file.Files.writeString(Path.of("logs/outlands-frame-dump.txt"), "",
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        boolean requested = false;
        if (ARMED.getAndSet(false) && armed < MAX_ARMED) {
            requested = true;
            armed++;
            burst = BURST;
        } else if (burst > 0) {
            requested = true;
            burst--;
        } else if (dumps >= MAX_DUMPS || frames % EVERY_FRAMES != 0) {
            return;
        }
        if (!requested && !interesting(ops)) {
            return;
        }
        if (!requested) {
            dumps++;
        }
        sampledTargets.clear();
        for (FrameDraws.Operation op : ops) {
            if (op instanceof FrameDraws.TargetBind bind && bind.target() != 0) {
                sampledTargets.add(bind.target());
            }
        }
        insertTargetReadbacks(ops);
        StringBuilder out = new StringBuilder(1 << 16);
        out.append("# frame ").append(frames).append(", ").append(ops.size()).append(" operations")
                .append(requested ? " (requested)" : "").append('\n');
        // Before the operations: the state changes from the frames that led here, so a frame that begins with a
        // viewport of 256x256 says which call left it that way.
        synchronized (RECENT) {
            for (String earlier : RECENT) {
                out.append("  earlier: ").append(earlier).append('\n');
            }
        }
        // What the game was told about the backend. A mod that branches on a capability takes the branch for the
        // backend it thinks it is on, and a picture that differs between backends is often this and not a draw.
        try {
            out.append("  caps: framebufferSupported=")
                    .append(net.minecraft.client.renderer.OpenGlHelper.framebufferSupported)
                    .append(" fboEnabled=")
                    .append(net.minecraft.client.Minecraft.getMinecraft().gameSettings.fboEnable)
                    .append(" shadersSupported=")
                    .append(net.minecraft.client.renderer.OpenGlHelper.areShadersSupported())
                    .append(" gameSettings.fboEnable=")
                    .append(net.minecraft.client.Minecraft.getMinecraft().gameSettings.fboEnable)
                    .append('\n');
        } catch (RuntimeException e) {
            out.append("  caps: unavailable (").append(e).append(")\n");
        }
        int index = 0;
        // Which image a draw lands in is the difference between an outline that never reached its target and one
        // that got lost inside the chain, and it is not visible from the draw itself.
        int target = 0;
        for (FrameDraws.Operation op : ops) {
            if (op instanceof FrameDraws.TargetBind bind) {
                target = bind.target();
            }
            index = append(out, index, op, target);
        }
        // Whatever the replay noted about the frame that just finished, under that frame's own heading: the cache
        // decision a layer took and the draws it issued are not in the operation list at all. This runs before the
        // replay of the frame being dumped, which is why the notes are the previous frame's - the prefix says so.
        List<String> finished = List.copyOf(notes);
        notes.clear();
        net.minecraftforge.client.render.state.backend.ImmediateMode.TEXGEN_NOTES = 0;
        if (!finished.isEmpty()) {
            try {
                StringBuilder tail = new StringBuilder(256);
                for (String note : finished) {
                    tail.append("  note: ").append(note).append('\n');
                }
                Files.writeString(Path.of("logs/outlands-frame-dump.txt"), tail,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        try {
            Files.writeString(Path.of("logs/outlands-frame-dump.txt"), out,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Whether a frame is worth dumping on its own.
     *
     * <p>Either a frame with a mod program in it (the model case), or one with a wide draw above the horizon (the
     * floating black box case): both are artifacts that cannot be chased without knowing which draw made them.</p>
     */
    private static boolean interesting(List<FrameDraws.Operation> ops) {
        for (FrameDraws.Operation op : ops) {
            if (!(op instanceof FrameDraws.Draw draw)) {
                continue;
            }
            if (draw.state().program() != null) {
                return true;
            }
            float[] rect = rect(draw);
            if (rect == null) {
                continue;
            }
            // A wide flat thing above the horizon: the floating black box, which is a model part.
            if (rect[1] - rect[0] > 0.25F && rect[2] > 0.05F && rect[3] - rect[2] < 0.6F) {
                return true;
            }
            // A small thing near the top left of the screen: the icon that sits at the same place in every screenshot,
            // which means it is drawn in screen space and something is placing it there.
            if (rect[0] > -0.45F && rect[1] < -0.15F && rect[2] > 0.7F && rect[3] < 1.0F) {
                return true;
            }
        }
        return false;
    }

    /**
     * One line per operation: a draw in full, and everything else by what it does to the frame.
     *
     * <p><b>The non-draw lines are the point.</b> A frame that draws nothing into a target and one that draws into it
     * and then composites it can look identical from the draw list alone, and "is the entity-outline chain running at
     * all" is exactly that question: it is three target binds and two full-screen program quads, or it is nothing.</p>
     */
    private static int append(StringBuilder out, int index, FrameDraws.Operation op, int target) {
        if (op instanceof FrameDraws.Draw draw) {
            DrawState state = draw.state();
            VertexLayout layout = draw.layout();
            float[] mvp = state.mvp();
            out.append(index++).append(' ')
                    .append(net.minecraftforge.client.render.stage.RenderStages.name(draw.stage()))
                    .append(' ')
                    .append(state.program() == null ? "stream" : "program " + state.program().id())
                    .append(" mode=").append(draw.mode())
                    .append(" n=").append(draw.vertexCount())
                    .append(" layout=").append(layout == null ? "-" : layout.format().getElements().size() + "elem")
                    .append(" ndc=").append(bounds(draw))
                    .append(String.format(Locale.ROOT, " col=(%.2f,%.2f,%.2f,%.2f)", state.color()[0],
                            state.color()[1], state.color()[2], state.color()[3]))
                    .append(" light=").append(state.lightmap() == null ? "-"
                            : String.format(Locale.ROOT, "(%.3f,%.3f)", state.lightmap()[0], state.lightmap()[1]))
                    .append(" tex=").append(state.texture())
                    .append(" tgt=").append(target)
                    .append(" overlay=").append(state.overlayMode())
                    // Fog is per draw and mixes toward its own colour, so a draw that comes out a flat wrong tint with
                    // no gradient is usually this: a distance that is wrong, or fog that should be off.
                    .append(state.fogEnabled()
                            ? String.format(Locale.ROOT, " fog=mode%d %.1f..%.1f col=(%.2f,%.2f,%.2f)",
                                    state.fogMode(), state.fogStart(), state.fogEnd(),
                                    state.fogColor()[0], state.fogColor()[1], state.fogColor()[2])
                            : " fog=off")
                    .append(" proj=").append(projection(state.programBlock()))
                    // The viewport, because a viewport left at a render target's size is invisible in the geometry:
                    // every draw still covers the same ndc box and only the picture comes out in one corner.
                    .append(" vp=").append(state.viewport()[2]).append('x').append(state.viewport()[3])
                    .append('@').append(state.viewport()[0]).append(',').append(state.viewport()[1])
                    .append(" depth=").append(state.depthTest() ? "on" : "off")
                    .append('/').append(state.depthWrite() ? "w" : "-")
                    .append('/').append(state.depthFunc())
                    .append(" blend=").append(state.blend()
                            ? String.format(Locale.ROOT, "(%d,%d,%d,%d)", state.blendSourceRgb(),
                                    state.blendDestinationRgb(), state.blendSourceAlpha(),
                                    state.blendDestinationAlpha())
                            : "off")
                    .append(" cull=").append(state.cull()
                            ? (state.cullFace() == 1028 ? "front" : state.cullFace() == 1032 ? "both" : "back")
                            : "off")
                    // The state a chain of dependent draws cannot be read from the picture: whether the draw sampled
                    // at all, which channels it may write, what rectangle limits it, and - for a coordinate that
                    // arrives undivided - whether the fragment stage is told to divide it. For draws into a render
                    // target and for draws that sample one, which are the two places these questions arise.
                    .append(target == 0 && !sampledTargets.contains(state.texture()) ? "" : String.format(Locale.ROOT,
                            " samples=%b writeMask=%s scissor=%s projective=%b alphaTest=%b/%d/%.3f texMatrix=%s",
                            state.samplesTexture(),
                            java.util.Arrays.toString(state.colorMask()),
                            state.scissorEnabled() ? java.util.Arrays.toString(state.scissor()) : "off",
                            state.projectiveTextureCoordinates(),
                            state.alphaTest(), state.alphaComparison(), state.alphaReference(),
                            state.textureMatrix() == null ? "none"
                                    : java.util.Arrays.toString(state.textureMatrix())))
                    .append(" v0=").append(firstVertex(draw))
                    .append(String.format(Locale.ROOT, " mvpT=(%.3f,%.3f,%.3f)", mvp[12], mvp[13], mvp[14]))
                    .append('\n');
            if (draw.vertexCount() <= ALL_VERTICES_UP_TO) {
                appendAllVertices(out, draw, index - 1);
            }
            return index;
        }
        out.append(index++).append(' ');
        switch (op) {
            case FrameDraws.TargetBind bind -> out.append("bind target=").append(bind.target())
                    .append(' ').append(bind.width()).append('x').append(bind.height())
                    .append(bind.setViewport() ? " +viewport" : "");
            case FrameDraws.Clear clear -> out.append("clear target=").append(clear.target())
                    .append(" mask=0x").append(Integer.toHexString(clear.mask()))
                    .append(String.format(Locale.ROOT, " color=(%.2f,%.2f,%.2f,%.2f) depth=%.3f stencil=%d",
                            clear.color()[0], clear.color()[1], clear.color()[2], clear.color()[3],
                            clear.depth(), clear.stencil()))
                    // A scissored clear only touches part of the target, which is the difference between "the sky was
                    // wiped" and "one corner of it was".
                    .append(clear.scissorEnabled()
                            ? " scissor=(" + clear.scissorBox()[0] + ',' + clear.scissorBox()[1] + ")-("
                                    + clear.scissorBox()[2] + ',' + clear.scissorBox()[3] + ")"
                            : " scissor=off");
            case FrameDraws.Blit blit -> out.append("blit ").append(blit.source()).append(" -> ")
                    .append(blit.destination())
                    .append(" from (").append(blit.sourceX0()).append(',').append(blit.sourceY0()).append(")-(")
                    .append(blit.sourceX1()).append(',').append(blit.sourceY1()).append(") to (")
                    .append(blit.destinationX0()).append(',').append(blit.destinationY0()).append(")-(")
                    .append(blit.destinationX1()).append(',').append(blit.destinationY1()).append(')');
            case FrameDraws.FramebufferCopy copy -> out.append("copy tex=").append(copy.texture())
                    .append(" src=(").append(copy.x()).append(',').append(copy.y()).append(')')
                    .append(' ').append(copy.width()).append('x').append(copy.height())
                    .append(" dst=(").append(copy.xOffset()).append(',').append(copy.yOffset()).append(')');
            case FrameDraws.ReadPixels read -> out.append("readpixels ").append(read.width()).append('x')
                    .append(read.height()).append(" at (").append(read.x()).append(',').append(read.y()).append(')');
            case FrameDraws.ApiFullscreen fullscreen -> out.append("api fullscreen ")
                    .append(net.minecraftforge.client.render.stage.RenderStages.name(fullscreen.stage()))
                    .append(" blend=").append(fullscreen.call().blend())
                    .append(" depth=").append(fullscreen.call().depth().test()
                            ? fullscreen.call().depth().compare() : "off")
                    .append(" cull=").append(fullscreen.call().cull())
                    .append(" instances=").append(fullscreen.call().instances())
                    .append(fullscreen.call().scissor() ? " scissor=" + fullscreen.call().scissorBox() : "");
            case FrameDraws.ApiDraw api -> out.append("api draw ")
                    .append(net.minecraftforge.client.render.stage.RenderStages.name(api.stage()))
                    .append(" blend=").append(api.call().blend())
                    .append(" depth=").append(api.call().depth().test()
                            ? api.call().depth().compare() : "off")
                    .append(" cull=").append(api.call().cull())
                    .append(" instances=").append(api.call().instances())
                    .append(api.call().scissor() ? " scissor=" + api.call().scissorBox() : "");
            case FrameDraws.TerrainLayer layer -> {
                float[] m = layer.mvp();
                out.append(net.minecraftforge.client.render.stage.RenderStages.name(layer.stage()))
                        .append(" layer=").append(layer.layer())
                        .append(" chunks=").append(layer.visibleChunks() == null ? 0 : layer.visibleChunks().size())
                        .append(" program=").append(layer.programState() == null
                                || layer.programState().program() == null
                                ? "stream" : layer.programState().program().id())
                        .append(String.format(Locale.ROOT, " view=(%.2f,%.2f,%.2f)", layer.viewX(), layer.viewY(),
                                layer.viewZ()))
                        .append(String.format(Locale.ROOT, " mvpT=(%.3f,%.3f,%.3f)", m[12], m[13], m[14]))
                        .append(" first=");
                if (layer.visibleChunks() != null) {
                    for (int i = 0; i < Math.min(4, layer.visibleChunks().size()); i++) {
                        out.append(i == 0 ? "" : ",").append(layer.visibleChunks().getLong(i));
                    }
                }
            }
            default -> out.append(op.getClass().getSimpleName());
        }
        out.append('\n');
        return index;
    }

    /**
     * The four numbers of a program's uniform block that decide whether a post-processing quad covers the screen.
     *
     * <p>A pass draws one full-screen quad and computes its clip position as {@code ProjMat * Position}, so the matrix
     * being zero is a pass that rasterises nothing - with no validation error, no warning and no difference in the
     * draw list. The block's first member is that matrix in every post-processing stage this project ships, so its
     * x/y scale and two translations are enough: {@code (2/width, -1, -2/height, 1)} for a 854x480 window.</p>
     */
    private static String projection(byte[] block) {
        if (block == null || block.length < 64) {
            return "none(" + (block == null ? -1 : block.length) + "B)";
        }
        java.nio.FloatBuffer floats =
                java.nio.ByteBuffer.wrap(block).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
        return String.format(Locale.ROOT, "(%.6f,%.6f,%.6f,%.6f)",
                floats.get(0), floats.get(3), floats.get(5), floats.get(7));
    }

    private static String bounds(FrameDraws.Draw draw) {
        float[] rect = rect(draw);
        if (rect == null) {
            return "-";
        }
        return String.format(Locale.ROOT, "x[%.2f,%.2f] y[%.2f,%.2f]", rect[0], rect[1], rect[2], rect[3]);
    }

    /**
     * The first vertex as it was handed over: position, uv, colour and lightmap, whichever the layout carries.
     *
     * <p>The point is to tell a black draw apart from a black texture: a vertex with a white colour and a sane uv that
     * still renders black means the sampling is wrong, and a vertex with a zero colour or a zero uv means the geometry
     * was recorded wrong.</p>
     */
    /** Draws up to this many vertices get every one of them listed, not just the first. */
    private static final int ALL_VERTICES_UP_TO = 32;

    /**
     * Writes every vertex of a small draw, one per line.
     *
     * <p>A line primitive is where "the shape is wrong" is a question about vertex order rather than about any state:
     * an eighteen-vertex strip that draws a diagonal across a block has to be read vertex by vertex to tell a wrong
     * order from a vertex that is simply in the wrong place.</p>
     */
    private static void appendAllVertices(StringBuilder out, FrameDraws.Draw draw, int index) {
        VertexLayout layout = draw.layout();
        byte[] data = draw.vertices();
        if (layout == null || data == null) {
            return;
        }
        ByteBuffer view = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
        for (int v = 0; v < draw.vertexCount(); v++) {
            int base = v * layout.stride();
            out.append("    ").append(index).append('.').append(v);
            for (VertexLayout.Attribute attribute : layout.attributes()) {
                if (!attribute.isAttribute() || attribute.offset() >= layout.stride()) {
                    continue;
                }
                int at = base + attribute.offset();
                appendAttribute(out, view, at, attribute);
            }
            out.append('\n');
        }
    }

    private static String firstVertex(FrameDraws.Draw draw) {
        VertexLayout layout = draw.layout();
        byte[] data = draw.vertices();
        if (layout == null || data == null || draw.vertexCount() == 0) {
            return "-";
        }
        ByteBuffer view = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
        StringBuilder out = new StringBuilder();
        for (VertexLayout.Attribute attribute : layout.attributes()) {
            if (!attribute.isAttribute() || attribute.offset() >= layout.stride()) {
                continue;
            }
            int at = attribute.offset();
            switch (attribute.usage()) {
                case POSITION -> out.append(String.format(Locale.ROOT, " p(%.2f,%.2f,%.2f)",
                        view.getFloat(at), view.getFloat(at + 4), view.getFloat(at + 8)));
                case UV -> {
                    // The second UV set is vanilla's lightmap (TEX_2S): two shorts, not two floats. Reading it as a
                    // float prints the two packed shorts as one nonsense number and runs into the next attribute -
                    // which showed up as NaN coordinates on every sky draw and cost an afternoon of chasing a fault
                    // in the game that was a fault in this line.
                    var type = attribute.type();
                    if (type == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType.SHORT
                            || type == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType.USHORT) {
                        int mask = type == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType.SHORT
                                ? 0xFFFF : 0xFFFF;
                        out.append(String.format(Locale.ROOT, " lm(block %d, sky %d)",
                                view.getShort(at) & mask, view.getShort(at + 2) & mask));
                    } else {
                        out.append(String.format(Locale.ROOT, " uv(%.3f,%.3f)",
                                view.getFloat(at), view.getFloat(at + 4)));
                    }
                }
                case COLOR -> out.append(String.format(Locale.ROOT, " c(%d,%d,%d,%d)",
                        view.get(at) & 0xFF, view.get(at + 1) & 0xFF, view.get(at + 2) & 0xFF, view.get(at + 3) & 0xFF));
                default -> {
                    if (attribute.count() == 2 && attribute.type()
                            == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType.USHORT) {
                        out.append(String.format(Locale.ROOT, " l(%d,%d)",
                                view.getShort(at) & 0xFFFF, view.getShort(at + 2) & 0xFFFF));
                    }
                }
            }
        }
        return out.isEmpty() ? "-" : out.toString().trim();
    }

    /**
     * Prints one attribute of one vertex, or a marker when the recorded bytes stop short of it.
     *
     * <p><b>Why the check.</b> This reads a byte array the draw recorded, and the attribute layout says how far into
     * it to look; when the two disagree the read throws out of the middle of the replay and takes the frame down. A
     * diagnostic that can stop the renderer is worse than no diagnostic, so the guard comes before every read.</p>
     */
    private static void appendAttribute(StringBuilder out, ByteBuffer view, int at,
                                        VertexLayout.Attribute attribute) {
        var type = attribute.type();
        boolean shortType = type == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType.SHORT
                || type == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType.USHORT;
        int needed = switch (attribute.usage()) {
            case POSITION -> 12;
            case COLOR -> 4;
            case UV -> shortType ? 4 : 8;
            default -> 4;
        };
        if (at < 0 || at + needed > view.limit()) {
            out.append(" ").append(attribute.usage().name().toLowerCase(Locale.ROOT)).append("(short)");
            return;
        }
        switch (attribute.usage()) {
            case POSITION -> out.append(String.format(Locale.ROOT, " p(%.2f,%.2f,%.2f)",
                    view.getFloat(at), view.getFloat(at + 4), view.getFloat(at + 8)));
            case COLOR -> out.append(String.format(Locale.ROOT, " c(%d,%d,%d,%d)",
                    view.get(at) & 0xFF, view.get(at + 1) & 0xFF, view.get(at + 2) & 0xFF,
                    view.get(at + 3) & 0xFF));
            case UV -> {
                // The second UV set is vanilla's lightmap (TEX_2S): two shorts, not two floats. Reading it as a float
                // printed the two packed shorts as one nonsense number and ran into the next attribute, which showed
                // up as NaN coordinates on every sky draw.
                if (shortType) {
                    out.append(String.format(Locale.ROOT, " lm(%d,%d)",
                            view.getShort(at) & 0xFFFF, view.getShort(at + 2) & 0xFFFF));
                } else {
                    out.append(String.format(Locale.ROOT, " uv(%.3f,%.3f)", view.getFloat(at), view.getFloat(at + 4)));
                }
            }
            default -> {
                if (attribute.count() == 2 && shortType) {
                    out.append(String.format(Locale.ROOT, " l(%d,%d)",
                            view.getShort(at) & 0xFFFF, view.getShort(at + 2) & 0xFFFF));
                }
            }
        }
    }

    /** The NDC rectangle the draw's positions cover: {minX, maxX, minY, maxY}, or null when it has no positions. */
    private static float[] rect(FrameDraws.Draw draw) {
        VertexLayout layout = draw.layout();
        byte[] data = draw.vertices();
        if (layout == null || data == null || draw.vertexCount() == 0) {
            return null;
        }
        int stride = layout.stride();
        int positionOffset = -1;
        for (VertexLayout.Attribute attribute : layout.attributes()) {
            if (attribute.usage() == VertexFormatElement.EnumUsage.POSITION) {
                positionOffset = attribute.offset();
                break;
            }
        }
        if (positionOffset < 0) {
            return null;
        }
        ByteBuffer view = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
        float[] mvp = draw.state().mvp();
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int vertex = 0; vertex < draw.vertexCount(); vertex++) {
            int at = vertex * stride + positionOffset;
            if (at + 12 > data.length) {
                break;
            }
            float x = view.getFloat(at), y = view.getFloat(at + 4), z = view.getFloat(at + 8);
            float w = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15];
            if (w == 0.0F) {
                continue;
            }
            float cx = (mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]) / w;
            float cy = (mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]) / w;
            minX = Math.min(minX, cx);
            maxX = Math.max(maxX, cx);
            minY = Math.min(minY, cy);
            maxY = Math.max(maxY, cy);
        }
        if (minX > maxX) {
            return null;
        }
        return new float[] {minX, maxX, minY, maxY};
    }
}
