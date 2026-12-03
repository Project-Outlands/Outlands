package net.minecraftforge.client.render.state.backend;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import net.minecraftforge.client.render.vertex.DrawState;
import net.minecraftforge.client.render.vertex.FrameDraws;
import net.minecraftforge.client.render.vertex.VertexLayout;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Display lists on the Vulkan backend: the recorded draws, kept as bytes.
 *
 * <p><b>Why recording is separable from drawing here.</b> A display list exists to avoid rebuilding static geometry.
 * The build pass produces vertex bytes through the ordinary stream path; the only thing that makes it a list is
 * that those bytes are kept instead of submitted. So this class holds them, and {@link #call} is the one operation
 * that needs a frame.</p>
 *
 * <p><b>What is kept per draw.</b> The layout, the primitive mode, the vertex count and the bytes - exactly the
 * arguments of {@link net.minecraftforge.client.render.vertex.VertexStreamBackend#draw}, so a replay is the same
 * call with the same arguments and no re-tessellation. The layout is a translation of the caller's
 * {@code VertexFormat}, so it is identical for every draw in a list and could be hoisted later; keeping it per draw
 * means a future multi-format list needs no change.</p>
 */
final class DisplayListVk implements DisplayListBackend {

    /** One recorded draw. */
    record Draw(VertexLayout layout, int mode, int vertexCount, byte[] vertices) {}

    private final Int2ObjectMap<List<Draw>> lists = new Int2ObjectLinkedOpenHashMap<>();
    private final Int2ObjectMap<List<Draw>> inProgress = new Int2ObjectOpenHashMap<>();
    /**
     * The lists that set the colour themselves, by name.
     *
     * <p>GL replays a list's <i>commands</i>, so a vertex inside it takes whatever colour is current when the list
     * is called - unless the list called {@code glColor} itself, in which case the vertex keeps what the list gave
     * it. Recording the bytes bakes the colour in either way, which is right for the second case and wrong for the
     * first: Betweenlands sets a translucent black and calls its sky dome, and the three fog layers over the rift
     * came out four to six times too opaque - enough to erase the rift's content, which is what the window read-back
     * measured (bright before those layers, gone after).</p>
     */
    private final Int2ObjectMap<Boolean> setsOwnColor = new Int2ObjectOpenHashMap<>();
    /** Whether the list being recorded has changed the colour since {@code glNewList}. */
    private boolean colorSetWhileRecording;
    /** A reusable copy of a stored draw with its colours replaced, for a replay that has to recolour. */
    private byte[] recoloured = new byte[0];
    private final DrawState cachedCallState = new DrawState();
    private Integer recording;
    /** Whether the list being recorded also draws its commands, i.e. {@code GL_COMPILE_AND_EXECUTE}. */
    private boolean compileAndExecute;
    private int nextName = 1;

    @Override
    public int generate(int range) {
        if (range <= 0) {
            throw new IllegalArgumentException("a display list range must be positive, got " + range);
        }
        int base = nextName;
        nextName += range;
        for (int i = 0; i < range; i++) {
            lists.put(base + i, new ArrayList<>());
        }
        return base;
    }

    @Override
    public void begin(int id, int glMode) {
        if (recording != null) {
            throw new IllegalStateException("already recording display list " + recording
                    + "; GL does not allow nesting");
        }
        if (glMode != 4864 && glMode != 4865) {
            throw new IllegalArgumentException("unknown display list compile mode " + glMode);
        }
        if (!lists.containsKey(id)) {
            throw new IllegalStateException("recording into ungenerated display list " + id);
        }
        recording = id;
        // GL_COMPILE_AND_EXECUTE also runs the commands while it records them. That is how Immersive Intelligence's
        // AMTQuads builds a model on the frame it first appears: glNewList(4865), draw, glEndList, and every later
        // frame glCallList. Treating it as GL_COMPILE would make the model invisible for one frame; refusing it, as
        // this did, made it a crash in the creative inventory.
        compileAndExecute = glMode == 4865;
        inProgress.put(id, new ArrayList<>());
        colorSetWhileRecording = false;
    }

    /**
     * Tells the list being recorded that the current colour changed.
     *
     * <p>Called from the frame state when {@code glColor} runs while a list is open. That is the one case where a
     * replay must keep the recorded colours: the list chose them.</p>
     */
    void noteColorChanged() {
        if (recording != null) {
            colorSetWhileRecording = true;
        }
    }

    @Override
    public void end() {
        if (recording == null) {
            throw new IllegalStateException("glEndList without glNewList");
        }
        int id = recording;
        List<Draw> raw = inProgress.remove(id);
        lists.put(id, consolidate(raw));
        setsOwnColor.put(Integer.valueOf(id), Boolean.valueOf(colorSetWhileRecording));
        recording = null;
        compileAndExecute = false;
    }

    private static List<Draw> consolidate(List<Draw> raw) {
        if (raw == null || raw.size() <= 1) {
            return raw;
        }
        List<Draw> merged = new ArrayList<>(raw.size());
        Draw current = null;
        for (int i = 0; i < raw.size(); i++) {
            Draw draw = raw.get(i);
            if (current == null) {
                current = draw;
            } else if (canMerge(current, draw)) {
                int totalVertices = current.vertexCount() + draw.vertexCount();
                byte[] combined = new byte[current.vertices().length + draw.vertices().length];
                System.arraycopy(current.vertices(), 0, combined, 0, current.vertices().length);
                System.arraycopy(draw.vertices(), 0, combined, current.vertices().length, draw.vertices().length);
                current = new Draw(current.layout(), current.mode(), totalVertices, combined);
            } else {
                merged.add(current);
                current = draw;
            }
        }
        if (current != null) {
            merged.add(current);
        }
        return merged;
    }

    private static boolean canMerge(Draw a, Draw b) {
        if (a.mode() != b.mode() || !a.layout().equals(b.layout())) {
            return false;
        }
        // Independent primitive modes: QUADS (7), TRIANGLES (4), LINES (1), POINTS (0)
        return a.mode() == 7 || a.mode() == 4 || a.mode() == 1 || a.mode() == 0;
    }

    @Override
    public Integer recording() {
        return recording;
    }

    @Override
    public void call(int id) {
        List<Draw> draws = lists.get(id);
        if (draws == null) {
            // GL's own rule: calling a name that is not a display list does nothing. Vanilla depends on it - the tail
            // of RenderGlobal.renderSky calls this.glSkyList2 unconditionally, but that field is only assigned on the
            // path that compiles lists, so with VBOs enabled it is still the -1 it was declared with. Throwing here
            // turned a harmless call the game has always made into a crash on the frame the sky first rendered.
            return;
        }
        if (draws.isEmpty()) {
            // A generated name that was never compiled. GL treats it as an empty list, and so must this: the call
            // would otherwise report "it holds 0 draws" as if something were missing.
            return;
        }
        if (!FrameDraws.isCollecting()) {
            int vertices = draws.stream().mapToInt(Draw::vertexCount).sum();
            throw new UnsupportedOperationException(
                    "cannot replay display list " + id + " on the Vulkan backend yet: it holds " + draws.size()
                            + " draws / " + vertices + " vertices, and replaying means drawing, which needs a frame that is collecting. Recording"
                            + " itself worked - that is why the list has contents. Needed: the backend to have begun"
                            + " collecting the frame, which happens once the device exists.");
        }
        // Replaying a list is recording its draws again: GL bakes the vertex data into the list and takes matrix and
        // enable state at call time, which is captured once per call into cachedCallState.
        var state = net.minecraftforge.client.render.state.backend.FrameStates.instance();
        if (state != null) {
            cachedCallState.captureFrom(state);
            boolean recolour = !Boolean.TRUE.equals(setsOwnColor.get(id));
            float[] color = state.currentColor();
            for (int i = 0; i < draws.size(); i++) {
                Draw draw = draws.get(i);
                if (recolour && color != null && color.length >= 4) {
                    ByteBuffer data = recoloured(draw, color);
                    if (data != null) {
                        FrameDraws.record(draw.layout(), draw.mode(), draw.vertexCount(), data, cachedCallState);
                        continue;
                    }
                }
                FrameDraws.record(draw.layout(), draw.mode(), draw.vertexCount(), draw.vertices(), cachedCallState);
            }
        }
    }

    /**
     * The stored bytes with every vertex's colour replaced by the current one, or {@code null} when this draw's
     * layout carries no four-component byte colour to replace.
     *
     * <p>Copied rather than patched in place: the list is replayed again next frame, under another colour.</p>
     */
    private ByteBuffer recoloured(Draw draw, float[] color) {
        VertexLayout layout = draw.layout();
        int stride = layout.stride();
        int colorAt = -1;
        for (VertexLayout.Attribute attribute : layout.attributes()) {
            if (attribute.usage() == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumUsage.COLOR
                    && attribute.count() >= 4
                    && attribute.type() == net.minecraft.client.renderer.vertex.VertexFormatElement.EnumType.UBYTE) {
                colorAt = attribute.offset();
                break;
            }
        }
        if (colorAt < 0 || colorAt + 4 > stride) {
            return null;
        }
        byte[] stored = draw.vertices();
        int bytes = draw.vertexCount() * stride;
        if (stored.length < bytes) {
            return null;
        }
        if (recoloured.length < bytes) {
            recoloured = new byte[Math.max(bytes, recoloured.length * 2)];
        }
        System.arraycopy(stored, 0, recoloured, 0, bytes);
        byte r = toByte(color[0]);
        byte g = toByte(color[1]);
        byte b = toByte(color[2]);
        byte a = toByte(color[3]);
        for (int vertex = 0; vertex < draw.vertexCount(); vertex++) {
            int at = vertex * stride + colorAt;
            recoloured[at] = r;
            recoloured[at + 1] = g;
            recoloured[at + 2] = b;
            recoloured[at + 3] = a;
        }
        return ByteBuffer.wrap(recoloured, 0, bytes).order(java.nio.ByteOrder.nativeOrder());
    }

    private static byte toByte(float value) {
        int scaled = Math.round(value * 255.0F);
        return (byte) Math.max(0, Math.min(255, scaled));
    }

    @Override
    public void delete(int id, int range) {
        for (int i = 0; i < range; i++) {
            lists.remove(id + i);
            inProgress.remove(id + i);
            setsOwnColor.remove(id + i);
        }
    }

    @Override
    public int drawCount(int id) {
        List<Draw> draws = lists.get(id);
        return draws == null ? 0 : draws.size();
    }

    // The list stores vertices and nothing else: a draw whose texture coordinates are projective would lose the flag
    // that says so, and replaying it would sample the atlas at an undivided coordinate. Nothing in the pack compiles
    // one - the only projective user draws its sphere straight through glVertex - so this is written down rather than
    // guarded against.

    /** Appends one draw to the list being recorded, if any. Returns whether it was consumed. */
    boolean capture(VertexLayout layout, int mode, int vertexCount, ByteBuffer data) {
        if (recording == null) {
            return false;
        }
        int id = recording;
        int bytes = vertexCount * layout.stride();
        byte[] copy = new byte[bytes];
        ByteBuffer view = data.duplicate();
        view.position(0);
        view.get(copy, 0, Math.min(bytes, view.remaining()));
        inProgress.get(id).add(new Draw(layout, mode, vertexCount, copy));
        if (compileAndExecute) {
            // The execute half. Recording the draw into the frame is what "execute" means here - and a frame that is
            // not collecting drops it, which is the same thing GL does when there is nothing to draw into. That is
            // the case a model built during startup hits.
            FrameDraws.record(layout, mode, vertexCount, data, DrawState.current());
        }
        return true;
    }
}
