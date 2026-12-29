package net.minecraftforge.client.render.api;

import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.render.vertex.VertexLayout;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The descriptor types refuse what the contract says they refuse, at the moment they are built.
 *
 * <p><b>Why records validate at all.</b> A malformed descriptor that is accepted here becomes a wrong picture later,
 * and a wrong picture is the single most expensive kind of bug in a renderer: there is nothing to read, only an image
 * to compare against an expectation. Everything that can be stated as a rule about the values is therefore stated in
 * the constructor, where the mod's own stack frame is still on the trace.</p>
 *
 * <p>The second theme is that arrays and maps are <em>copied</em>. A descriptor outlives the call that built it, and a
 * caller mutating its own colour array afterwards must not change what the frame draws.</p>
 */
class RenderApiTypesTest {

    @Test
    void aTwoDimensionalTextureIsOneImageAndSaysSo() {
        TextureDesc one = TextureDesc.of(64, 32, TextureFormat.RGBA8_UNORM);
        assertEquals(1, one.layers());
        assertEquals(Dimensions.D2, one.dims());

        assertThrows(IllegalArgumentException.class,
                () -> texture(64, 32, 3, 1, Dimensions.D2),
                "three layers of a 2D texture is an array, and calling it 2D would hide the layer index");
        assertThrows(IllegalArgumentException.class,
                () -> texture(64, 32, 1, 4, Dimensions.D2));
        assertThrows(IllegalArgumentException.class,
                () -> texture(64, 32, 5, 1, Dimensions.CUBE),
                "a cube has six faces");
        assertThrows(IllegalArgumentException.class,
                () -> texture(0, 32, 1, 1, Dimensions.D2));
    }

    private static TextureDesc texture(int width, int height, int layers, int depth, Dimensions dims) {
        return new TextureDesc(width, height, layers, depth, dims, TextureFormat.RGBA8_UNORM, true,
                SamplerDesc.NEAREST);
    }

    @Test
    void depthCannotBeWrittenWithoutBeingTested() {
        assertThrows(IllegalArgumentException.class, () -> new Depth(false, true, Depth.Compare.LESS),
                "writing depth without testing it writes the value the draw never compared");
        assertFalse(Depth.OFF.test());
        assertNull(Depth.OFF.compare(), "no test means no comparison, and saying LESS would be a lie that reads as one");
        assertEquals(Depth.Compare.LESS_OR_EQUAL, Depth.READ.compare());
        assertTrue(Depth.READ_WRITE.write());
    }

    @Test
    void aMeshCarriesItsOwnIndexSize() {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION);
        assertEquals(0, new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES).indexSize());
        assertEquals(2, new MeshDesc(layout, IndexType.U16, Topology.TRIANGLES).indexSize());
        assertEquals(4, new MeshDesc(layout, IndexType.U32, Topology.TRIANGLES).indexSize());
    }

    @Test
    void aPassSaysWhatItDoesWithEveryAttachment() {
        Texture color = texture();
        Texture depth = texture(TextureDesc.of(8, 8, TextureFormat.DEPTH32));
        Texture other = texture();
        Target target = target(new TargetDesc(List.of(color, other), depth));
        List<AttachmentOp> ops = new ArrayList<>();
        ops.add(AttachmentOp.clear(color, 0F, 0F, 0F, 1F));
        ops.add(AttachmentOp.keep(other));
        ops.add(AttachmentOp.clearTo(depth, 1F));
        PassDesc pass = new PassDesc(target, ops, null);

        ops.clear();

        assertEquals(3, pass.ops().size(), "the ops list is the pass's, not the caller's");
        assertThrows(IllegalArgumentException.class, () -> new PassDesc(target, List.of(), null),
                "a pass that says nothing about its contents would inherit whatever the last pass left");
        assertThrows(IllegalArgumentException.class, () -> new PassDesc(null, pass.ops(), null),
                "a pass that does not own the attachments cannot clear them");
        assertTrue(PassDesc.current().ops().isEmpty());
        assertNull(PassDesc.current().target(), "no target is the ordinary case: draw where I am called");
        assertNull(pass.anchor(), "no anchor means 'where I was called from', which is the normal case");
        assertEquals("after:terrain.layer", pass.at("after:terrain.layer").anchor());
    }

    @Test
    void aPassThatOwnsATargetSaysCLEARorKEEPForEveryAttachmentAndNothingElse() {
        Texture color = texture();
        Texture depth = texture(TextureDesc.of(8, 8, TextureFormat.DEPTH32));
        Texture stranger = texture();
        Target target = target(new TargetDesc(List.of(color), depth));

        assertThrows(IllegalArgumentException.class,
                () -> new PassDesc(target, List.of(AttachmentOp.clear(color, 0F, 0F, 0F, 1F)), null),
                "the depth attachment has no op, so its contents would be whatever the last pass left");
        assertThrows(IllegalArgumentException.class,
                () -> new PassDesc(target, List.of(AttachmentOp.clearTo(depth, 1F)), null),
                "the colour attachment has no op");
        assertThrows(IllegalArgumentException.class,
                () -> new PassDesc(target, List.of(AttachmentOp.clear(color, 0F, 0F, 0F, 1F),
                        AttachmentOp.clearTo(depth, 1F), AttachmentOp.clear(stranger, 0F, 0F, 0F, 1F)), null),
                "an op naming a texture that is not attached would clear a buffer the mod did not mean to touch");
        assertThrows(IllegalArgumentException.class,
                () -> new PassDesc(target, List.of(AttachmentOp.clear(color, 0F, 0F, 0F, 1F),
                        AttachmentOp.keep(color), AttachmentOp.clearTo(depth, 1F)), null),
                "two ops for one attachment is two answers to one question");
    }

    @Test
    void theClearingHelperCoversEveryAttachmentOfTheTarget() {
        Texture color = texture();
        Texture other = texture();
        Texture depth = texture(TextureDesc.of(8, 8, TextureFormat.DEPTH32));
        Target target = target(new TargetDesc(List.of(color, other), depth));

        PassDesc clearingDepth = PassDesc.clearing(target, color, 0F, 0F, 0F, 1F, depth);
        assertEquals(3, clearingDepth.ops().size());
        assertEquals(Content.CLEAR, clearingDepth.ops().get(0).content());
        assertSame(color, clearingDepth.ops().get(0).target());
        assertEquals(Content.KEEP, clearingDepth.ops().get(1).content(), "the other colour attachment is kept");
        assertSame(other, clearingDepth.ops().get(1).target());
        assertEquals(Content.CLEAR, clearingDepth.ops().get(2).content());
        assertSame(depth, clearingDepth.ops().get(2).target());

        PassDesc keepingDepth = PassDesc.clearing(target, color, 0F, 0F, 0F, 1F, null);
        assertEquals(Content.KEEP, keepingDepth.ops().get(2).content(), "no depth named means the depth is kept");

        assertThrows(IllegalArgumentException.class,
                () -> PassDesc.clearing(target, texture(), 0F, 0F, 0F, 1F, null),
                "clearing a texture the target does not own would be a no-op the mod cannot see");
        assertThrows(IllegalArgumentException.class,
                () -> PassDesc.clearing(target, color, 0F, 0F, 0F, 1F, texture(TextureDesc.of(8, 8, TextureFormat.DEPTH32))),
                "and so would clearing a depth texture that is not the target's");
    }

    @Test
    void aDrawCanBeKeptWithDifferentValues() {
        // A pass anchored to a position in the frame runs later than the call that issued the draw, and the caller
        // is free to keep writing to the values it handed over. So a backend has to be able to keep the draw with a
        // copy - and nothing else about the draw may change, or the picture the mod asked for is not the picture
        // that runs.
        Uniforms first = uniforms();
        Uniforms second = uniforms();
        DrawCall call = new DrawCall(program(), first, mesh(), Blend.ALPHA, Depth.READ, Cull.FRONT, 3, true,
                new Rect(1, 2, 3, 4));

        DrawCall kept = call.withUniforms(second);

        assertSame(second, kept.uniforms(), "the values are the ones the backend was handed");
        assertSame(call.program(), kept.program());
        assertSame(call.mesh(), kept.mesh());
        assertEquals(call.blend(), kept.blend());
        assertEquals(call.depth(), kept.depth());
        assertEquals(call.cull(), kept.cull());
        assertEquals(call.instances(), kept.instances());
        assertEquals(call.scissorBox(), kept.scissorBox());
        assertSame(first, call.uniforms(), "and the call the mod made is untouched");
    }

    private static Program program() {
        return new Program() {
            @Override
            public ProgramDesc desc() {
                throw new UnsupportedOperationException("a test program has no descriptor");
            }

            @Override
            public void close() {
            }
        };
    }

    private static Mesh mesh() {
        return new Mesh() {
            @Override
            public MeshDesc desc() {
                throw new UnsupportedOperationException("a test mesh has no descriptor");
            }

            @Override
            public void upload(java.nio.ByteBuffer vertices, java.nio.ByteBuffer indices) {
            }

            @Override
            public void close() {
            }
        };
    }

    private static Texture texture() {
        return texture(TextureDesc.of(8, 8, TextureFormat.RGBA8_UNORM));
    }

    /** A texture that is only ever compared by identity, which is what an attachment is. */
    private static Texture texture(TextureDesc desc) {
        return new Texture() {
            @Override
            public TextureDesc desc() {
                return desc;
            }

            @Override
            public void upload(java.nio.ByteBuffer pixels, int level) {
            }

            @Override
            public void close() {
            }
        };
    }

    private static Target target(TargetDesc desc) {
        return new Target() {
            @Override
            public TargetDesc desc() {
                return desc;
            }

            @Override
            public void close() {
            }
        };
    }

    private static Pass pass(PassDesc desc) {
        return new Pass() {
            @Override
            public PassDesc desc() {
                return desc;
            }

            @Override
            public void close() {
            }
        };
    }

    private static Uniforms uniforms() {
        return new Uniforms() {
            @Override
            public Uniforms texture(String name, Texture texture, Sampler sampler) {
                return this;
            }

            @Override
            public Uniforms mat4(String name, float[] value) {
                return this;
            }

            @Override
            public Uniforms vec4(String name, float x, float y, float z, float w) {
                return this;
            }

            @Override
            public Uniforms vec3(String name, float x, float y, float z) {
                return this;
            }

            @Override
            public Uniforms vec2(String name, float x, float y) {
                return this;
            }

            @Override
            public Uniforms f32(String name, float value) {
                return this;
            }

            @Override
            public Uniforms i32(String name, int value) {
                return this;
            }

            @Override
            public Uniforms clear() {
                return this;
            }
        };
    }

    @Test
    void keepingAnAttachmentHasNoClearValueAndClearingCopiesIts() {
        Texture color = texture();

        assertNull(AttachmentOp.keep(color).clearValue());

        float[] written = {0.25F, 0.5F, 0.75F, 1F};
        AttachmentOp op = new AttachmentOp(color, Content.CLEAR, written);
        written[0] = 9F;

        assertEquals(0.25F, op.clearValue()[0], "the op owns its value; the caller's array is history");
        op.clearValue()[0] = 42F;
        assertEquals(0.25F, op.clearValue()[0], "and reading it hands out a copy, so a record stays a value");
        assertThrows(IllegalArgumentException.class, () -> new AttachmentOp(color, Content.CLEAR, new float[] {1F}),
                "clearing needs four channels");
        assertThrows(IllegalArgumentException.class, () -> new AttachmentOp(color, Content.CLEAR, null));
    }

    @Test
    void aProgramNeedsBothStagesAndDoesNotLetTheCallerEditThemAfterwards() {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION);
        Map<Stage, String> sources = new EnumMap<>(Stage.class);
        sources.put(Stage.VERTEX, "#version 120\nvoid main() {}\n");
        sources.put(Stage.FRAGMENT, "#version 120\nvoid main() {}\n");
        ProgramDesc program = new ProgramDesc(sources, layout);

        sources.remove(Stage.FRAGMENT);
        assertEquals(2, program.sources().size(), "the program owns its sources");
        assertThrows(UnsupportedOperationException.class,
                () -> program.sources().put(Stage.VERTEX, "something else"));

        assertThrows(IllegalArgumentException.class,
                () -> new ProgramDesc(Map.of(Stage.VERTEX, "#version 120\nvoid main() {}\n"), layout),
                "v1 draws with two stages, and a program that says it has one cannot be built");
        Map<Stage, String> blank = new EnumMap<>(Stage.class);
        blank.put(Stage.VERTEX, "#version 120\nvoid main() {}\n");
        blank.put(Stage.FRAGMENT, "   ");
        assertThrows(IllegalArgumentException.class, () -> new ProgramDesc(blank, layout));
    }

    @Test
    void aDrawCallSaysEverythingItNeeds() {
        VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION);
        Texture color = texture();
        Target target = target(TargetDesc.color(color));
        Pass pass = pass(PassDesc.clearing(target, color, 0F, 0F, 0F, 1F, null));
        Program program = program();
        Mesh mesh = mesh();

        DrawCall call = DrawCall.of(program, null, mesh);
        assertEquals(Blend.REPLACE, call.blend());
        assertEquals(Cull.BACK, call.cull(), "the winding is fixed by the contract, so the default can be specific");
        assertEquals(1, call.instances());
        assertNull(call.scissorBox());
        assertEquals(1.0F, call.lineWidth(), "the ordinary draw uses one-pixel lines");

        assertThrows(IllegalArgumentException.class, () -> DrawCall.of(program, null, mesh).blending(null));
        assertThrows(IllegalArgumentException.class,
                () -> new DrawCall(program, null, mesh, Blend.ALPHA, Depth.READ, Cull.BACK, 0, false, null),
                "a draw draws at least once");
        assertThrows(IllegalArgumentException.class,
                () -> new DrawCall(program, null, mesh, Blend.ALPHA, Depth.READ, Cull.BACK, 1, true, null),
                "scissor enabled with no box would cut everything or nothing, and the two are indistinguishable");
        assertNotNull(pass);
    }

    @Test
    void additiveAlphaBlendIsPreservedByDrawBuilders() {
        DrawCall plain = DrawCall.of(program(), null, mesh());
        DrawCall glowing = plain.blending(Blend.ADDITIVE_ALPHA);

        assertEquals(Blend.ADDITIVE_ALPHA, glowing.blend());
        assertEquals(Blend.ADDITIVE_ALPHA, glowing.noDepth().blend());
        assertEquals(Blend.ADDITIVE_ALPHA, glowing.withLineWidth(2.0F).blend());
        assertEquals(Blend.REPLACE, plain.blend(), "the original draw is untouched");
    }

    @Test
    void lineWidthIsExplicitAndPreservedByBuilders() {
        Program program = program();
        Mesh mesh = mesh();
        DrawCall plain = DrawCall.of(program, null, mesh);
        DrawCall thick = plain.withLineWidth(2.5F);

        assertEquals(2.5F, thick.lineWidth());
        assertEquals(2.5F, thick.blending(Blend.ADDITIVE).lineWidth());
        assertEquals(2.5F, thick.noDepth().lineWidth());
        assertEquals(2.5F, thick.withStencil(Stencil.write(1)).lineWidth());
        assertEquals(2.5F, thick.withBias(new DepthBias(0.0F, -1.0F)).lineWidth());
        assertEquals(2.5F, thick.withUniforms(null).lineWidth());
        assertEquals(1.0F, plain.lineWidth(), "the call it came from is untouched");

        assertThrows(IllegalArgumentException.class, () -> plain.withLineWidth(0.5F));
        assertThrows(IllegalArgumentException.class, () -> plain.withLineWidth(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> plain.withLineWidth(Float.POSITIVE_INFINITY));
    }

    @Test
    void aCameraOwnsItsMatricesAndHandsOutCopies() {
        float[] view = new float[16];
        float[] projection = new float[16];
        float[] viewProjection = new float[16];
        float[] inverse = new float[16];
        view[0] = 1F;
        projection[5] = 1F;
        viewProjection[0] = 1F;
        inverse[0] = 1F;

        Camera camera = new Camera(view, projection, viewProjection, inverse, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0);
        view[0] = 99F;
        projection[5] = 99F;
        viewProjection[0] = 99F;
        inverse[0] = 99F;

        assertEquals(1F, camera.view()[0], "the caller's array is history");
        assertEquals(1F, camera.projection()[5]);
        assertEquals(1F, camera.viewProjection()[0]);
        assertEquals(1F, camera.inverseViewProjection()[0]);

        camera.view()[0] = 42F;
        camera.projection()[5] = 42F;
        camera.viewProjection()[0] = 42F;
        camera.inverseViewProjection()[0] = 42F;
        assertEquals(1F, camera.view()[0], "and reading hands out a copy: the same camera is the previous frame's"
                + " camera in the next frame, so a mod writing into it would be rewriting history");
        assertEquals(1F, camera.projection()[5]);
        assertEquals(1F, camera.viewProjection()[0]);
        assertEquals(1F, camera.inverseViewProjection()[0]);

        assertEquals(new Camera(new float[16], new float[16], new float[16], new float[16], 0, 0, 0, 0, 0, 0),
                new Camera(new float[16], new float[16], new float[16], new float[16], 0, 0, 0, 0, 0, 0),
                "two cameras with the same values are the same camera, which arrays by identity would not say");
        assertThrows(IllegalArgumentException.class,
                () -> new Camera(null, new float[16], new float[16], new float[16], 0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Camera(new float[16], new float[15], new float[16], new float[16], 0, 0, 0, 0, 0, 0),
                "a matrix of fifteen floats is a typo, and a projection with one would put the whole frame in one place");
    }

    @Test
    void aFrameViewRefusesWhatCannotBeAFrame() {
        Rect viewport = new Rect(0, 0, 1920, 1080);

        assertDoesNotThrow(() -> new FrameView(0, 0.0, 0.0F, 0.0F, new Rect(0, 0, 0, 0), null, null),
                "no frame has begun is an answer, not an error");
        assertThrows(IllegalArgumentException.class,
                () -> new FrameView(-1, 0.0, 0.0F, 0.0F, viewport, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new FrameView(1, -0.5, 0.0F, 0.0F, viewport, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new FrameView(1, Double.NaN, 0.0F, 0.0F, viewport, null, null),
                "a NaN time would go into a mod's shader and stay there");
        assertThrows(IllegalArgumentException.class,
                () -> new FrameView(1, 0.0, -0.001F, 0.0F, viewport, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new FrameView(1, 0.0, 0.0F, 0.0F, null, null, null));
    }

    @Test
    void aTargetIsAtLeastOneAttachmentAndDoesNotShareTheCallersList() {
        Texture color = texture();
        List<Texture> colors = new ArrayList<>();
        colors.add(color);
        TargetDesc target = new TargetDesc(colors, null);

        colors.clear();

        assertEquals(1, target.colors().size());
        assertNull(target.depth());
        assertThrows(IllegalArgumentException.class, () -> new TargetDesc(List.of(), null),
                "a target with nothing attached has nowhere to draw");
    }

    @Test
    void aStencilNamesAComparisonAndAnOperationForEachOutcome() {
        Stencil marking = Stencil.write(1);
        assertEquals(Depth.Compare.ALWAYS, marking.compare());
        assertEquals(1, marking.reference());
        assertEquals(Stencil.EVERY_BIT, marking.compareMask());
        assertEquals(Stencil.EVERY_BIT, marking.writeMask(), "marking has to be able to write");
        assertEquals(Stencil.Op.REPLACE, marking.pass(), "what passes both tests becomes the reference");
        assertEquals(Stencil.Op.KEEP, marking.depthFail(), "what the depth test rejects stays unmarked: the mark is"
                + " the shape as it is visible, not as it is drawn");

        Stencil inside = Stencil.equal(1);
        assertEquals(Depth.Compare.EQUAL, inside.compare());
        assertEquals(0, inside.writeMask(), "a draw that only tests must not disturb the mask it reads");
        assertEquals(Stencil.Op.KEEP, inside.pass());
        assertEquals(Depth.Compare.NOT_EQUAL, Stencil.notEqual(1).compare());

        assertThrows(IllegalArgumentException.class,
                () -> new Stencil(null, 0, 0xFF, 0xFF, Stencil.Op.KEEP, Stencil.Op.KEEP, Stencil.Op.KEEP));
        assertThrows(IllegalArgumentException.class,
                () -> new Stencil(Depth.Compare.EQUAL, 0, 0xFF, 0xFF, null, Stencil.Op.KEEP, Stencil.Op.KEEP));
        assertThrows(IllegalArgumentException.class,
                () -> new Stencil(Depth.Compare.EQUAL, 0, 0xFF, 0xFF, Stencil.Op.KEEP, null, Stencil.Op.KEEP));
        assertThrows(IllegalArgumentException.class,
                () -> new Stencil(Depth.Compare.EQUAL, -1, 0xFF, 0xFF, Stencil.Op.KEEP, Stencil.Op.KEEP,
                        Stencil.Op.KEEP),
                "a negative reference would be a different number on a backend whose stencil values are unsigned");
        assertThrows(IllegalArgumentException.class,
                () -> new Stencil(Depth.Compare.EQUAL, 0, -1, 0xFF, Stencil.Op.KEEP, Stencil.Op.KEEP,
                        Stencil.Op.KEEP));
        assertThrows(IllegalArgumentException.class,
                () -> new Stencil(Depth.Compare.EQUAL, 0, 0xFF, -1, Stencil.Op.KEEP, Stencil.Op.KEEP,
                        Stencil.Op.KEEP));
    }

    @Test
    void aDepthBiasIsANumber() {
        assertThrows(IllegalArgumentException.class, () -> new DepthBias(Float.NaN, 0.0F),
                "a NaN offset would make every depth the draw writes NaN, which no depth test can compare");
        assertThrows(IllegalArgumentException.class, () -> new DepthBias(0.0F, Float.POSITIVE_INFINITY));
        assertEquals(-1.0F, new DepthBias(0.0F, -1.0F).units(),
                "a negative bias pulls the draw toward the camera, which is what a decal wants");
    }

    @Test
    void colorWriteMaskIsExplicitAndPreservedByBuilders() {
        Program program = program();
        Mesh mesh = mesh();
        DrawCall plain = new DrawCall(program, null, mesh, Blend.ALPHA, Depth.READ_WRITE, Cull.BACK,
                1, false, null);

        assertEquals(ColorWriteMask.ALL, plain.colorWriteMask());
        DrawCall depthOnly = plain.withColorWriteMask(ColorWriteMask.NONE);
        assertEquals(ColorWriteMask.NONE, depthOnly.colorWriteMask());
        assertEquals(ColorWriteMask.NONE, depthOnly.blending(Blend.ADDITIVE).colorWriteMask());
        assertEquals(ColorWriteMask.NONE, depthOnly.noDepth().colorWriteMask());
        assertEquals(ColorWriteMask.NONE, depthOnly.withStencil(Stencil.write(1)).colorWriteMask());
        assertEquals(ColorWriteMask.NONE, depthOnly.withBias(new DepthBias(0.0F, -1.0F)).colorWriteMask());
        assertEquals(ColorWriteMask.NONE, depthOnly.withUniforms(null).colorWriteMask());
        assertEquals(ColorWriteMask.NONE, depthOnly.withLineWidth(2.0F).colorWriteMask());
        assertEquals(ColorWriteMask.ALL, plain.colorWriteMask(), "the call it came from is untouched");
        assertThrows(IllegalArgumentException.class, () -> plain.withColorWriteMask(null));
    }

    @Test
    void aDrawSaysWhetherItHasStencilStateAndABias() {
        Program program = program();
        Mesh mesh = mesh();
        DrawCall plain = new DrawCall(program, null, mesh, Blend.ALPHA, Depth.READ, Cull.FRONT, 3, true,
                new Rect(1, 2, 3, 4));

        assertNull(plain.stencil(), "the nine values this record had before stencil existed build the same draw");
        assertNull(plain.bias());
        assertEquals(plain, new DrawCall(program, null, mesh, Blend.ALPHA, Depth.READ, Cull.FRONT, 3, true,
                new Rect(1, 2, 3, 4), null, null));

        DrawCall marking = plain.withStencil(Stencil.write(1)).withBias(new DepthBias(0.0F, -1.0F));
        assertEquals(Stencil.write(1), marking.stencil());
        assertEquals(new DepthBias(0.0F, -1.0F), marking.bias());
        assertEquals(plain.blend(), marking.blend(), "everything else is the same draw");
        assertEquals(plain.scissorBox(), marking.scissorBox());
        assertNull(plain.stencil(), "and the call it came from is untouched");

        assertNull(marking.withStencil(null).stencil(), "null takes the state away again");
        assertNull(marking.withBias(null).bias());
        assertEquals(marking.stencil(), marking.blending(Blend.ADDITIVE).stencil(),
                "the builders that already existed keep both");
        assertEquals(marking.stencil(), marking.noDepth().stencil());
        assertEquals(marking.bias(), marking.withUniforms(null).bias());
    }
}
