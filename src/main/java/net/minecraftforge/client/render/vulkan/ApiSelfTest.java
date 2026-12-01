package net.minecraftforge.client.render.vulkan;

import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.Uniforms;
import net.minecraftforge.client.render.vertex.VertexLayout;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.Map;

/**
 * A quad drawn through the render API, so the one path this backend implements can be looked at.
 *
 * <p><b>Why a self-test and not a unit test.</b> Everything the API does above the command buffer can be tested
 * offline - the state mapping, the block writes, the refusals - and is. What cannot is whether the picture appears: a
 * wrong viewport flip, a mesh whose vertices are in the wrong order for the winding, a program whose block never made
 * it into the arena, each of those draws nothing or draws somewhere else, and none of them throws. A quad in the corner
 * of the frame is the smallest thing that tells those apart from working code.</p>
 *
 * <p><b>Off by default, and on its own it proves nothing about the game.</b> It draws into whatever the frame was
 * rendering into, with culling and depth off so that the winding question does not confound it, tinted a colour nothing
 * in the pack uses. Enable it with {@code -Doutlands.render.api.selftest=true}.</p>
 */
final class ApiSelfTest {

    /** Whether the draw is enabled, read once: the property cannot change while the game runs. */
    private static final boolean ENABLED = Boolean.getBoolean("outlands.render.api.selftest");

    /**
     * Straight into clip space, so the test does not depend on a projection it would have to get right first.
     *
     * <p>The attribute is {@code vec3} because that is what the pipeline's location 0 is: three floats at offset 0 of
     * the 28-byte canonical vertex. Reading it as a {@code vec4} works too - a three-component format gives w = 1 -
     * and the old self-test did exactly that.</p>
     */
    private static final String VERTEX = """
            #version 450
            layout(location = 0) in vec3 Position;
            void main() {
                gl_Position = vec4(Position.xy, 0.0, 1.0);
            }
            """;

    /**
     * The one uniform the test needs, declared the way a mod would: a plain {@code uniform vec4}.
     *
     * <p>Vulkan has no loose uniforms, so the preprocessor collects this into a block and the API's {@code Uniforms}
     * finds it by name. That collection is half of what the test verifies, which is why the colour is not a constant in
     * the source.</p>
     */
    private static final String FRAGMENT = """
            #version 450
            uniform vec4 Tint;
            layout(location = 0) out vec4 fragColor;
            void main() {
                fragColor = Tint;
            }
            """;

    /** The quad, in the canonical layout: position (3 floats), colour, uv, lightmap. */
    private static final float[][] CORNERS = {
            {-0.98F, 0.60F}, {-0.72F, 0.60F}, {-0.72F, 0.96F}, {-0.98F, 0.96F},
    };

    private static Program program;
    private static Mesh opaque;
    private static Mesh blended;
    private static Pass pass;
    private static boolean failed;

    private ApiSelfTest() {}

    /** Draws the quad into this frame, once the first time and then every frame. */
    static void draw(RenderApi api) {
        if (!ENABLED || failed) {
            return;
        }
        try {
            if (program == null) {
                create(api);
            }
            // Two draws, because they answer different questions. The first is opaque and answers "did the path draw
            // at all". The second is 85% alpha over the same background and answers "did the blend reach the
            // pipeline" - and it is a second pipeline state for the same program, so it also proves the pipeline key
            // carries the blend rather than reusing the first draw's.
            Uniforms solid = api.uniforms().vec4("Tint", 0.55F, 0.05F, 0.65F, 1.0F);
            api.draw(pass, new DrawCall(program, solid, opaque, Blend.REPLACE, Depth.OFF, Cull.NONE, 1, false, null));
            Uniforms translucent = api.uniforms().vec4("Tint", 0.10F, 0.75F, 0.75F, 0.45F);
            api.draw(pass, new DrawCall(program, translucent, blended, Blend.ALPHA, Depth.OFF, Cull.NONE, 1, false,
                    null));
        } catch (RuntimeException e) {
            // Once: a failure here is a bug in the API's own path, and repeating it every frame would bury the first
            // report - which is the one with the stack frame that explains it.
            failed = true;
            org.apache.logging.log4j.LogManager.getLogger("Outlands|render")
                    .error("the render API self-test could not draw; it will not try again", e);
        }
    }

    private static void create(RenderApi api) {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.ITEM);
        Map<Stage, String> sources = new EnumMap<>(Stage.class);
        sources.put(Stage.VERTEX, VERTEX);
        sources.put(Stage.FRAGMENT, FRAGMENT);
        program = api.program(new ProgramDesc(sources, layout, Topology.TRIANGLES));
        pass = api.pass(PassDesc.current());
        opaque = api.mesh(new MeshDesc(layout, IndexType.U32, Topology.TRIANGLES));
        blended = api.mesh(new MeshDesc(layout, IndexType.U32, Topology.TRIANGLES));
        upload(opaque, vertices(layout, 0.0F));
        upload(blended, vertices(layout, 0.29F));
    }

    /** Hands one mesh its geometry, freeing the buffers the upload only copies from. */
    private static void upload(Mesh mesh, ByteBuffer vertexData) {
        ByteBuffer indexData = indices();
        try {
            mesh.upload(vertexData, indexData);
        } finally {
            MemoryUtil.memFree(vertexData);
            MemoryUtil.memFree(indexData);
        }
    }

    /** The four corners as the canonical 28-byte vertex, laid out by the layout rather than by hand. */
    private static ByteBuffer vertices(VertexLayout layout, float dx) {
        int stride = layout.stride();
        ByteBuffer data = MemoryUtil.memAlloc(stride * CORNERS.length);
        try {
            for (int i = 0; i < CORNERS.length; i++) {
                int at = i * stride;
                data.putFloat(at, CORNERS[i][0] + dx);
                data.putFloat(at + 4, CORNERS[i][1]);
                data.putFloat(at + 8, 0.0F);
                // White, so the shader's tint is the only colour: a vertex colour bug would then show as a dark quad
                // rather than as a plausible one.
                data.put(at + 12, (byte) 0xFF).put(at + 13, (byte) 0xFF)
                        .put(at + 14, (byte) 0xFF).put(at + 15, (byte) 0xFF);
                data.putFloat(at + 16, 0.0F);
                data.putFloat(at + 20, 0.0F);
                // The lightmap: a packed coordinate the shader does not read, but the layout has a slot for it.
                data.putShort(at + 24, (short) 0);
                data.putShort(at + 26, (short) 0);
            }
            return data.position(0);
        } catch (RuntimeException e) {
            MemoryUtil.memFree(data);
            throw e;
        }
    }

    private static ByteBuffer indices() {
        ByteBuffer data = MemoryUtil.memAlloc(6 * Integer.BYTES);
        int[] triangles = {0, 1, 2, 0, 2, 3};
        for (int i = 0; i < triangles.length; i++) {
            data.putInt(i * Integer.BYTES, triangles[i]);
        }
        return data.position(0);
    }
}
