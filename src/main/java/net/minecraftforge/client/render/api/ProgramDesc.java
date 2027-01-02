package net.minecraftforge.client.render.api;

import net.minecraftforge.client.render.vertex.VertexLayout;

import java.util.EnumMap;
import java.util.Map;

/**
 * A graphics program: its stages and the vertex layout it reads.
 *
 * <p><b>The layout is declared, not inferred.</b> Vulkan's vertex input is pipeline state, so a program has to know
 * its attributes before it is built; GL could infer it from whichever pointer call ran last, which is exactly the
 * coupling this API does not want. Declaring it here also means the mesh and the program cannot disagree: the mesh's
 * layout has to equal the program's {@link #layout()}.</p>
 *
 * <p><b>Topology belongs to the mesh.</b> A program does not choose whether its input is triangles, lines or points;
 * the {@link MeshDesc} does, and every draw using that mesh has the same primitive topology.</p>
 *
 * <p><b>Vertex shaders write Vulkan clip space.</b> {@code gl_Position} uses y-down NDC and depth in {@code [0, w]}.
 * Backends convert internally. The identifiers {@code uOutlandsApiFlipY} and {@code outlandsApiMain} are reserved for
 * that conversion and must not be declared by a mod.</p>
 *
 * <p><b>Portable minimum ({@link CapabilityGroup#CORE}).</b> The textured, tinted triangle path used by
 * {@link net.minecraftforge.client.render.gui.GuiLayer} accepts GLSL {@code #version 150} source with one
 * declaration per line: {@code in vec3 position}, {@code in vec2 uv0}, {@code in vec4 color} for
 * {@code POSITION_TEX_COLOR}, matching {@code out}/{@code in} varyings, column-major {@code mat4} transforms,
 * vector and scalar tint uniforms, {@code texture(sampler2D, uv)} and one {@code out vec4} fragment colour.
 * Bind by uniform name, not by native location, array index or struct member path. Use plain,
 * unconditional declarations with literal names and types
 * for inputs that must remain writable if optimized out. GL reflection alone cannot distinguish a removed
 * preprocessor branch from a declaration the compiler optimized away. Supply transforms explicitly, not via
 * fixed-function built-ins.</p>
 *
 * <p>This is a source convention, not a requirement for a native GLSL 1.50 compiler or support for arbitrary
 * GLSL. GL links on first draw submission, even for an anchored pass: linking identifies the resource bindings
 * to retain; sampling and rasterization still happen at execution. A compilation failure identifies the
 * backend, stage and cause.</p>
 */
public record ProgramDesc(Map<Stage, String> sources, VertexLayout layout) {

    public ProgramDesc {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("a program needs at least one stage");
        }
        EnumMap<Stage, String> copy = new EnumMap<>(Stage.class);
        for (Map.Entry<Stage, String> entry : sources.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()) {
                throw new IllegalArgumentException("a program stage needs a name and a source");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        if (!copy.containsKey(Stage.VERTEX) || !copy.containsKey(Stage.FRAGMENT)) {
            throw new IllegalArgumentException("v1 draws with a vertex and a fragment stage, got " + copy.keySet());
        }
        sources = java.util.Collections.unmodifiableMap(copy);
        if (layout == null) {
            throw new IllegalArgumentException("a program needs a vertex layout");
        }
    }

    /** The vertex stage's source. */
    public String source(Stage stage) {
        String source = sources.get(stage);
        if (source == null) {
            throw new IllegalArgumentException("this program has no " + stage + " stage");
        }
        return source;
    }
}
