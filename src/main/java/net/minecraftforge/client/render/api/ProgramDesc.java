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
 * <p><b>v1 takes the layouts the backend can feed.</b> The shim's normalised layout is what a mesh is written in today;
 * a program that reads something else is refused by name rather than drawn with the wrong strides.</p>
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
