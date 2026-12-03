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
    public static void note(String line) {
        if (active()) {
            notes.add(frames + " " + line);
        }
    }

    static void maybeDump(List<FrameDraws.Operation> ops) {
        if (!ENABLED) {
            return;
        }
        frames++;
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
        StringBuilder out = new StringBuilder(1 << 16);
        out.append("# frame ").append(frames).append(", ").append(ops.size()).append(" operations")
                .append(requested ? " (requested)" : "").append('\n');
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
                    .append(" proj=").append(projection(state.programBlock()))
                    .append(" depth=").append(state.depthTest() ? "on" : "off")
                    .append('/').append(state.depthWrite() ? "w" : "-")
                    .append('/').append(state.depthFunc())
                    .append(" blend=").append(state.blend() ? "on" : "off")
                    .append(" cull=").append(state.cull() ? "on" : "off")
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
