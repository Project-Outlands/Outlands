package net.minecraftforge.client.render.model;

import net.minecraft.client.model.ModelRenderer;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.Uniforms;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.function.Predicate;

/**
 * GL implementation of the built-in model effect. The shader is an implementation detail of this backend.
 *
 * <p><b>Nothing is cached.</b> A baked mesh belongs to the caller, which bakes once and closes it when its model goes
 * away, so there is no mesh cache here to go stale on a resource reload. The effect keeps its program handle
 * until shutdown; it never owns the mesh or texture passed to a draw.</p>
 *
 * <p><b>Lighting.</b> A lit draw multiplies by {@code 0.65 + 0.35 * max(dot(n, l), 0)} with a fixed light direction
 * rather than by the lightmap, and alpha below 0.1 is discarded. Both are this shader's simplifications, not part of
 * the effect's contract.</p>
 */
public final class GlModelRenderApi implements ModelRenderApi {

    private final RenderApi api;
    private Program program;
    private boolean closed;

    public GlModelRenderApi(RenderApi api) {
        this.api = api;
    }

    @Override
    public boolean isAvailable() {
        return !closed && api.caps().supports(CapabilityGroup.MODEL_EFFECT);
    }

    @Override
    public Mesh bake(ModelRenderer part, float scale) {
        return mesh(ModelBaker.vertices(part, scale));
    }

    @Override
    public Mesh bakeHierarchy(ModelRenderer root, float scale, Predicate<ModelRenderer> include) {
        return mesh(ModelBaker.vertices(root, scale, include));
    }

    @Override
    public void draw(Pass pass, Mesh mesh, Texture texture, Matrix4fc meshToClip, Matrix4fc normalToLight, int tint,
                     Blend blend, Depth depth, float unlit) {
        draw(pass, mesh, texture, meshToClip, normalToLight, tint, blend, depth, unlit, Cull.BACK);
    }

    @Override
    public void draw(Pass pass, Mesh mesh, Texture texture, Matrix4fc meshToClip, Matrix4fc normalToLight, int tint,
                     Blend blend, Depth depth, float unlit, Cull cull) {
        ensureOpen();
        Uniforms uniforms = api.uniforms()
                .mat4("uMeshToClip", meshToClip)
                .mat4("uNormalToLight", normalToLight)
                .vec3("uTint", ((tint >>> 16) & 0xFF) / 255.0f, ((tint >>> 8) & 0xFF) / 255.0f, (tint & 0xFF) / 255.0f)
                .f32("uUnlit", unlit)
                .texture("image", texture, null);
        api.draw(pass, new DrawCall(program(), uniforms, mesh, blend, depth, cull, 1, false, null));
    }

    private Mesh mesh(ByteBuffer vertices) {
        ensureOpen();
        Mesh mesh = api.mesh(new MeshDesc(ModelBaker.LAYOUT, IndexType.NONE, Topology.TRIANGLES));
        mesh.upload(vertices, null);
        return mesh;
    }

    private Program program() {
        if (program == null) program = createProgram();
        return program;
    }

    /** Releases only the built-in effect's own handle, not caller-owned baked meshes or images. */
    public void close() {
        if (closed) return;
        closed = true;
        if (program != null) {
            program.close();
            program = null;
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("the model effect is closed");
    }

    private Program createProgram() {
        EnumMap<Stage, String> sources = new EnumMap<>(Stage.class);
        sources.put(Stage.VERTEX, """
                #version 150
                in vec3 position;
                in vec2 uv0;
                in vec3 normal;
                uniform mat4 uMeshToClip;
                uniform mat4 uNormalToLight;
                out vec2 vUv;
                out vec3 vNormal;
                void main() {
                  gl_Position = uMeshToClip * vec4(position, 1.0);
                  vUv = uv0;
                  vNormal = (uNormalToLight * vec4(normal, 0.0)).xyz;
                }
                """);
        sources.put(Stage.FRAGMENT, """
                #version 150
                in vec2 vUv;
                in vec3 vNormal;
                uniform sampler2D image;
                uniform vec3 uTint;
                uniform float uUnlit;
                out vec4 fragColor;
                void main() {
                  vec4 texel = texture(image, vUv);
                  if (texel.a < 0.1) discard;
                  float diffuse = 0.65 + 0.35 * max(dot(normalize(vNormal), normalize(vec3(0.3, 0.8, 0.4))), 0.0);
                  float lighting = mix(diffuse, 1.0, uUnlit);
                  fragColor = vec4(texel.rgb * uTint * lighting, texel.a);
                }
                """);
        return api.program(new ProgramDesc(sources, ModelBaker.LAYOUT));
    }
}
