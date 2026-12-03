package net.minecraftforge.client.render.state.backend;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.render.vertex.FrameDraws;
import net.minecraftforge.client.render.vertex.VertexLayout;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Accumulates the vertices between {@code glBegin} and {@code glEnd} and hands them on as one draw.
 *
 * <p><b>What immediate mode actually is.</b> Not a primitive the hardware has - it is a client-side buffer that GL
 * fills one vertex at a time and flushes at {@code glEnd}. Vulkan has no equivalent because it does not need one:
 * the same thing is "build the vertices, then one draw call".</p>
 *
 * <p><b>Only one caller in the game.</b> {@code FontRenderer} draws glyph quads this way, and it is the only place
 * vanilla still uses it - the rest of the game goes through {@code Tessellator}. So this covers text and nothing
 * else, which is why it is a small accumulator rather than a general command recorder.</p>
 *
 * <p><b>What it writes.</b> The canonical layout, directly - no conversion step, because there is no input format
 * to convert from. Attributes vanilla sets but the layout has no room for (normals) are accepted and dropped:
 * {@code FontRenderer} is the only caller and text is not lit, so the normal it never sets would have nothing to act
 * on. Lit geometry reaches the lighting model through the normal <i>inside</i> its vertex format instead - see
 * {@link net.minecraftforge.client.render.vertex.LightingModel}.</p>
 */
public final class ImmediateMode {

    /** Notes written this frame about the texture-coordinate generation, bounded. */
    public static int TEXGEN_NOTES;

    /** The canonical layout: what {@code VertexConverter} produces and the terrain shader consumes. */
    private static final int STRIDE = 28;

    private int mode = -1;
    private byte[] vertices = new byte[256 * STRIDE];
    private int vertexCount;
    private float texU;
    private float texV;

    /**
     * Whether the texture coordinates written for this run already went through the texture matrix.
     *
     * <p>They are transformed here rather than at conversion only when a coordinate was generated, because that is the
     * case that needs the generated r and q; the vertex conversion applies the matrix's 2D part otherwise. Both must
     * not happen, or the matrix lands twice.</p>
     */
    private boolean texCoordsFinal;
    /** Whether the vertex uv is an undivided projective coordinate, to be divided by clip w in the fragment stage. */
    private boolean projectiveTexCoords;

    /** Whether a {@code glBegin} is open. */
    public boolean isActive() {
        return mode >= 0;
    }

    /**
     * Starts accumulating.
     *
     * @throws IllegalStateException if a begin is already open, which GL also rejects
     */
    public void begin(int glMode) {
        if (mode >= 0) {
            throw new IllegalStateException("glBegin(" + mode + ") is already open");
        }
        mode = glMode;
        vertexCount = 0;
        texU = 0.0F;
        texV = 0.0F;
        texCoordsFinal = false;
    }

    public void texCoord(float u, float v) {
        texU = u;
        texV = v;
    }

    /**
     * Adds one vertex with the current texture coordinate and the frame state's current colour.
     *
     * <p>The colour is read here rather than passed in because that is where vanilla puts it:
     * {@code GlStateManager.color(...)} is called once and applies to every vertex until changed.</p>
     */
    public void vertex(float x, float y, float z, float[] color) {
        if (mode < 0) {
            throw new IllegalStateException("glVertex3f outside glBegin");
        }
        int base = vertexCount * STRIDE;
        if (base + STRIDE > vertices.length) {
            vertices = Arrays.copyOf(vertices, Math.max(vertices.length * 2, base + STRIDE));
        }
        ByteBuffer out = ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder());
        out.putFloat(base, x);
        out.putFloat(base + 4, y);
        out.putFloat(base + 8, z);
        out.put(base + 12, toByte(color[0]));
        out.put(base + 13, toByte(color[1]));
        out.put(base + 14, toByte(color[2]));
        out.put(base + 15, toByte(color[3]));
        // A generated coordinate replaces the one glTexCoord set, which is what GL does when the generation for that
        // coordinate is enabled - and the texture matrix is applied to the result here rather than at conversion,
        // because that matrix is projective and needs the generated r and q. Betweenlands' sky rift maps a sphere's
        // position through the camera's projection this way: without the divide it samples the texture at a
        // coordinate hundreds of units wide, which shows nothing that looks like a rift.
        FrameState frame = FrameStates.forNonGl();
        if (frame != null && frame.texGenActive()) {
            float[] generated = {texU, texV, 0.0F, 1.0F};
            frame.texGenSTQR(x, y, z, generated);
            float[] matrix = frame.textureMatrix();
            if (matrix != null) {
                float sx = matrix[0] * generated[0] + matrix[4] * generated[1]
                        + matrix[8] * generated[2] + matrix[12] * generated[3];
                float sy = matrix[1] * generated[0] + matrix[5] * generated[1]
                        + matrix[9] * generated[2] + matrix[13] * generated[3];
                float sw = matrix[3] * generated[0] + matrix[7] * generated[1]
                        + matrix[11] * generated[2] + matrix[15] * generated[3];
                // A projective matrix does not get its divide here. GL divides by q per fragment, and a per-vertex
                // divide is only close when q barely varies across a triangle - which is not the case for the shape
                // that uses this: a sphere of radius 55 drawn around the camera has triangles whose w spans the whole
                // of it. Pre-dividing put the seams between those triangles on screen as hard edges, which is what
                // the rift's "regularly arranged triangles" were.
                //
                // The undivided value goes to the vertex, and the fragment stage divides by its own interpolated clip
                // w. That is exact whenever the texture matrix's q is the draw's own w - true for every matrix built
                // from the draw's projection and modelview, which is how the one measured user builds it (the w row
                // of T*S*P*M is -(M's second row) for a GL projection, whatever M is).
                boolean projective = matrix[3] != 0.0F || matrix[7] != 0.0F
                        || matrix[11] != 0.0F || matrix[15] != 1.0F;
                if (projective) {
                    generated[0] = sx;
                    generated[1] = sy;
                    projectiveTexCoords = true;
                } else if (Math.abs(sw) > 1.0e-6F) {
                    generated[0] = sx / sw;
                    generated[1] = sy / sw;
                }
                if (net.minecraftforge.client.render.vulkan.FrameDump.active() && TEXGEN_NOTES++ == 0) {
                    // The matrix itself, once: whether it is T*S*P*M as the mod builds it or something else is
                    // arithmetic on these sixteen numbers, not something to infer from the resulting coordinates.
                    net.minecraftforge.client.render.vulkan.FrameDump.note(String.format(java.util.Locale.ROOT,
                            "texgen texture matrix = [%s]", java.util.Arrays.toString(matrix)));
                    // The two matrices the mod composed it from. A perspective divides by -z in GL's convention, so a
                    // modelview whose third row has a positive z leaves the sphere behind the eye: w comes out
                    // negative and the divide mirrors every coordinate out of the texture.
                    float[] modelview = frame.readMatrixValues(2982);
                    float[] projection = frame.readMatrixValues(2983);
                    net.minecraftforge.client.render.vulkan.FrameDump.note("texgen modelview row2 = ("
                            + modelview[2] + ", " + modelview[6] + ", " + modelview[10] + ", " + modelview[14] + ")");
                    net.minecraftforge.client.render.vulkan.FrameDump.note("texgen projection row3 = ("
                            + projection[3] + ", " + projection[7] + ", " + projection[11] + ", "
                            + projection[15] + ")");
                }
                if (net.minecraftforge.client.render.vulkan.FrameDump.active() && TEXGEN_NOTES++ < 6) {
                    // The projection divide is the whole content of the rift's mapping: a w near zero leaves the
                    // coordinate hundreds of units wide, which samples the clamp edge - black - everywhere the
                    // sphere covers, and that is what the picture looked like.
                    net.minecraftforge.client.render.vulkan.FrameDump.note(String.format(
                            java.util.Locale.ROOT,
                            "texgen obj=(%.1f,%.1f,%.1f) stqr=(%.2f,%.2f,%.2f,%.2f) s/w=%s t/w=%s -> uv=(%.3f,%.3f)",
                            x, y, z, generated[0], generated[1], generated[2], generated[3],
                            Math.abs(sw) > 1.0e-6F ? String.format(java.util.Locale.ROOT, "%.2f", sx / sw) : "skipped",
                            Math.abs(sw) > 1.0e-6F ? String.format(java.util.Locale.ROOT, "%.2f", sy / sw) : "skipped",
                            texU, texV));
                }
                texCoordsFinal = true;
            }
            out.putFloat(base + 16, generated[0]);
            out.putFloat(base + 20, generated[1]);
        } else {
            out.putFloat(base + 16, texU);
            out.putFloat(base + 20, texV);
        }
        // Full brightness: immediate-mode geometry has no lightmap, and the shader would otherwise multiply by zero.
        out.putShort(base + 24, (short) 0xFFFF);
        out.putShort(base + 26, (short) 0xFFFF);
        vertexCount++;
    }

    /**
     * Finishes and submits the accumulated draw.
     *
     * @return the number of vertices submitted, which is zero when nothing was drawn
     */
    public int end() {
        if (mode < 0) {
            throw new IllegalStateException("glEnd without glBegin");
        }
        int submitted = vertexCount;
        int submittedMode = mode;
        boolean finalCoords = texCoordsFinal;
        boolean projectiveCoords = projectiveTexCoords;
        texCoordsFinal = false;
        projectiveTexCoords = false;
        mode = -1;
        vertexCount = 0;
        if (submitted == 0) {
            return 0;
        }
        ByteBuffer data = ByteBuffer.wrap(vertices, 0, submitted * STRIDE).order(ByteOrder.nativeOrder());
        // A display list being compiled keeps the bytes instead of drawing them. This has to come first: during
        // glNewList there is no frame, and the branch below treats that as an error - which is right for a draw
        // issued out of nowhere and wrong for one being recorded.
        if (net.minecraftforge.client.render.state.backend.DisplayLists.capture(
                VertexLayout.of(DefaultVertexFormats.BLOCK), submittedMode, submitted, data)) {
            return submitted;
        }
        // Straight into the frame's draw list: it is already in the canonical layout, so no conversion follows.
        // A false return means no frame was collecting, and dropping the draw silently is exactly the failure mode
        // this project keeps rejecting - it looks like missing text with no explanation.
        net.minecraftforge.client.render.vertex.DrawState state =
                net.minecraftforge.client.render.vertex.DrawState.current();
        if (finalCoords) {
            // The texture matrix was applied per vertex, so the conversion must not apply its 2D part again.
            state.textureCoordinatesFinal();
        }
        if (projectiveCoords) {
            // ... and this one is still waiting for its divide, which only the fragment stage can do.
            state.markProjectiveTextureCoordinates();
        }
        if (!FrameDraws.record(VertexLayout.of(DefaultVertexFormats.BLOCK), submittedMode, submitted, data, state)) {
            throw new IllegalStateException("immediate-mode draw of " + submitted + " vertices arrived while no frame"
                    + " was collecting draws; it would have been dropped");
        }
        return submitted;
    }

    /** Discards an open block without submitting, for teardown. */
    public void reset() {
        mode = -1;
        vertexCount = 0;
    }

    private static byte toByte(float value) {
        int scaled = (int) (value * 255.0F);
        return (byte) Math.max(0, Math.min(255, scaled));
    }
}
