package net.minecraftforge.client.render.vulkan.shader;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Brings OpenGL-era GLSL forward to something shaderc can compile for Vulkan.
 *
 * <p><b>Why this is necessary rather than convenient.</b> shaderc refuses any version below 1.40 when the target is
 * Vulkan SPIR-V, and every one of the game's post-processing shaders - the entity outline among them - is
 * {@code #version 120}. A mod or shader pack is no different: the sources in the wild are written for a GL context,
 * not for SPIR-V. So the text has to be rewritten before it reaches the compiler, and that rewriting is this
 * class's entire job.</p>
 *
 * <p><b>What is rewritten.</b> Only what 1.50 renamed or removed, and only in code - never inside a comment:</p>
 * <ul>
 *   <li>{@code attribute} becomes {@code in} in a vertex shader;</li>
 *   <li>{@code varying} becomes {@code out} in a vertex shader and {@code in} in a fragment shader;</li>
 *   <li>{@code gl_FragColor} becomes a declared output. GLSL 1.50 has no such built-in;</li>
 *   <li>{@code texture2D}, {@code texture2DProj}, {@code textureCube} and {@code shadow2D} become their
 *       {@code texture*} equivalents;</li>
 *   <li>plain uniforms are collected into one uniform block. Vulkan GLSL does not allow a non-opaque uniform outside
 *       a block at all, and every one of the game's post-processing shaders declares several
 *       ({@code uniform mat4 ModelViewMat;} and friends). Samplers stay where they are: those are opaque and legal
 *       on their own.</li>
 *   <li>the fixed-function built-ins a GL-era shader reads - {@code gl_Vertex}, {@code gl_Color},
 *       {@code gl_MultiTexCoord0/1}, {@code gl_TexCoord[]}, {@code gl_ModelViewProjectionMatrix},
 *       {@code gl_ModelViewMatrix}, {@code gl_NormalScale} - become declared inputs, varyings and a push-constant
 *       matrix. They do not exist in GLSL 1.50, and without this a whole class of mod shaders fails to compile:
 *       Immersive Intelligence's eight post-processing stages all use {@code gl_TexCoord} and {@code gl_Color}, and
 *       every one of them was rejected with "undeclared identifier".</li>
 * </ul>
 *
 * <p>Attribute locations and uniform bindings are not handled here: shaderc assigns those when asked
 * ({@link GlslCompiler} asks). That split keeps this a text rewrite with no opinions about the pipeline, which is
 * the only way it can be tested against the game's own shaders.</p>
 */
public final class GlslPreprocessor {

    /** Bump whenever the rewritten text changes; the shader disk cache keys on this value. */
    static final int VERSION = 2;

    /**
     * The version the rewrite targets.
     *
     * <p>450 rather than the 1.40 minimum, because the two things this rewrite has to add - an explicit
     * {@code binding} on the uniform block and locations on user inputs and outputs - are only core syntax from 420
     * and 430 onwards. Targeting the minimum would mean emitting {@code #extension} lines to get them back, which is
     * strictly more to go wrong.</p>
     */
    private static final String TARGET_VERSION = "450";

    /** The name the collected uniforms are reached through after the rewrite. */
    private static final String UNIFORM_BLOCK = "outlandsUniforms";
    /**
     * Identifiers that are legal in GLSL 1.20 and reserved in the 4.x the rewrite targets.
     *
     * <p>{@code sample} is the one that bites: it became a built-in interpolation function in 4.00, and vanilla's own
     * blur shader declares {@code vec4 sample = ...}. Defined away to a name that cannot collide, which renames the
     * declaration and every use together. The trade-off is stated rather than hidden: a shader that <i>calls</i> the
     * 4.x built-in {@code sample()} would have the call renamed too, which is why only the words already reserved by
     * the sources this has to compile are listed.</p>
     */
    private static final List<String> RESERVED_SINCE_4X = List.of("sample");

    /**
     * Names that were free helper functions in GLSL 1.20 but became built-ins in 1.30. A source that declared one
     * under {@code #version 120} is rewritten to a private name; a source that is already 1.30 or newer keeps the
     * built-in meaning. Twilight Forest's {@code pulsing_yellow.frag} declares {@code round(float)}, which otherwise
     * compiles as a conflicting overload and reports the error at its {@code mod()} call instead of the declaration.
     */
    private static final List<String> BUILTIN_SINCE_1_30 = List.of("round");

    /**
     * The types a uniform block member may have.
     *
     * <p>A uniform whose type is not on this list is a uniform of a type the shader declared itself - a struct,
     * almost always. The block is emitted at the top of the source, before the shader's own declarations, so such a
     * member would name a type that does not exist yet and the compiler would answer with a syntax error about a
     * name it has never heard of. The shader is refused by name instead.</p>
     */
    private static final Set<String> BUILTIN_TYPES = Set.of(
            "float", "double", "bool", "int", "uint",
            "vec2", "vec3", "vec4", "ivec2", "ivec3", "ivec4", "uvec2", "uvec3", "uvec4",
            "bvec2", "bvec3", "bvec4", "dvec2", "dvec3", "dvec4",
            "mat2", "mat3", "mat4", "mat2x2", "mat2x3", "mat2x4", "mat3x2", "mat3x3", "mat3x4",
            "mat4x2", "mat4x3", "mat4x4",
            "dmat2", "dmat3", "dmat4", "dmat2x2", "dmat2x3", "dmat2x4", "dmat3x2", "dmat3x3", "dmat3x4",
            "dmat4x2", "dmat4x3", "dmat4x4");

    /** The block's type name, which has to differ from the instance name in a named block. */
    private static final String UNIFORM_BLOCK_TYPE = "OutlandsUniforms";

    private GlslPreprocessor() {}

    /**
     * Rewrites {@code source} so that it can be compiled for Vulkan.
     *
     * @return the rewritten source. A source that is already 1.40 or newer is returned with its built-ins rewritten
     *         and its version untouched, which is what {@code gl_FragColor} in a 1.50 shader needs.
     */
    public static String forVulkan(String source, GlslCompiler.Stage stage) {
        return forVulkan(source, stage, false);
    }

    /**
     * Rewrites {@code source} for a program whose {@code gl_Position} the shader computes from a matrix of its own.
     *
     * <p>The render API's programs: the projection and view are the mod's, sent through its own uniforms, so there is
     * nothing here for the backend to convert in a matrix - {@link #forVulkan(String, GlslCompiler.Stage, boolean)}
     * leaves a shader that reads the push-constant matrix alone, because that matrix was converted when it was
     * written. See {@link #remapClipDepth}.</p>
     */
    public static String forApi(String source, GlslCompiler.Stage stage) {
        return forApi(source, stage, List.of());
    }

    /**
     * Rewrites {@code source} for a program whose {@code gl_Position} the shader computes from a matrix of its own,
     * with the program's other stage's uniforms in the same block.
     *
     * <p><b>Why the two stages have to agree on one block.</b> The block is one descriptor, one buffer, and one
     * layout - and the two stages of a program share it. Their layouts have to be the same, because a descriptor
     * cannot mean two things at once, and the members' offsets are decided per module: the vertex stage's first
     * member is at 0 and the fragment stage's first member is at 0 as well, whatever they are. When the two stages
     * declare different uniforms, the fragment stage's member lands on the vertex stage's, and the vertex stage reads
     * the fragment's value where its matrix should be.</p>
     *
     * <p>Measured, and not suspected: a probe drew the same quad two ways - three {@code vec3} uniforms and one
     * {@code mat4} - and each landed where a matrix whose <em>first column</em> had been replaced by the draw's own
     * fragment tint would put it. Four shapes, four tints, four places, and the arithmetic matched all four to a
     * thousandth.</p>
     *
     * <p>So the two stages declare the same members in the same order: the union of what the program declares, in
     * each stage's block. A member the stage does not use is still declared - the compiler keeps it, and the layout
     * is what makes the two stages' blocks the same object.</p>
     *
     * @param shared the program's uniform declarations, both stages' together, in the order the block will have them
     */
    public static String forApi(String source, GlslCompiler.Stage stage, List<String> shared) {
        return forVulkan(source, stage, false, true, shared);
    }

    /**
     * Rewrites {@code source}, optionally for a draw that reads the terrain's compact vertex layout.
     *
     * <p><b>Why a variant and not a second preprocessor.</b> Everything except the attribute declarations is identical:
     * the version rewrite, {@code attribute}/{@code varying}, {@code gl_FragColor}, the uniform block, and the wrapper
     * that fills the fixed-function defaults and calls the shader's own {@code main}. Only where those defaults
     * <i>come from</i> differs - a 28-byte float vertex on the stream path, a 16-byte packed one on the terrain - and
     * the wrapper already exists to bridge exactly that.</p>
     *
     * <p><b>What the terrain layout gives.</b> Three attributes: {@code ivec4} relative position with the lightmap
     * packed into its fourth component, {@code vec2} uv, {@code vec4} baked colour. The chunk's offset from the camera
     * rides in the push constant, because a per-chunk draw is what a program-bearing layer gets. There is no normal:
     * a shader that reads {@code gl_Normal} cannot be served and has to be refused by name rather than fed a zero.</p>
     */
    public static String forVulkan(String source, GlslCompiler.Stage stage, boolean terrainAttributes) {
        return forVulkan(source, stage, terrainAttributes, false);
    }

    private static String forVulkan(String source, GlslCompiler.Stage stage, boolean terrainAttributes,
                                    boolean glClipDepth) {
        return forVulkan(source, stage, terrainAttributes, glClipDepth, List.of());
    }

    private static String forVulkan(String source, GlslCompiler.Stage stage, boolean terrainAttributes,
                                    boolean glClipDepth, List<String> shared) {
        if (source == null) {
            throw new IllegalArgumentException("shader source is null");
        }
        List<String> lines = new ArrayList<>(List.of(source.split("\n", -1)));

        int versionIndex = -1;
        int version = 0;
        for (int i = 0; i < lines.size(); i++) {
            String trimmed = lines.get(i).trim();
            if (trimmed.startsWith("#version")) {
                versionIndex = i;
                version = parseVersion(trimmed);
                break;
            }
        }
        if (versionIndex < 0) {
            // GLSL 1.10 has no #version directive. Treating it as 110 is what the spec says, and it needs the same
            // rewrite as 120.
            version = 110;
        }

        // Renamed before the main rewrite, while a call still says texture2D: afterwards the call is texture(...) and
        // a rename of the variable would take the call with it.
        versionIndex = renameShadowingDeclarations(lines, versionIndex);
        boolean needsOutput = source.contains("gl_FragColor");
        List<String> rewritten = new ArrayList<>(lines.size() + 2);
        // One scanner across the whole source: a block comment that opens on one line and closes on another has to
        // stay a comment in between, and a per-line flag forgets that.
        boolean[] inBlockComment = {false};
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (i == versionIndex) {
                rewritten.add("#version " + (version < 140 ? TARGET_VERSION : String.valueOf(version)));
                continue;
            }
            rewritten.add(rewriteCode(line, stage, inBlockComment));
        }
        if (versionIndex < 0) {
            // No directive: it goes at the very top, where a #version must be.
            rewritten.add(0, "#version " + TARGET_VERSION);
            versionIndex = 0;
        }
        // Renamed before anything else is inserted, so the defines are in effect for the whole source.
        for (String reserved : RESERVED_SINCE_4X) {
            if (containsWord(source, reserved)) {
                rewritten.add(versionIndex + 1, "#define " + reserved + " outlands_" + reserved);
                versionIndex++;
            }
        }
        if (version < 130) {
            for (String builtin : BUILTIN_SINCE_1_30) {
                if (containsWord(source, builtin)) {
                    rewritten.add(versionIndex + 1, "#define " + builtin + " outlands_" + builtin);
                    versionIndex++;
                }
            }
        }
        if (needsOutput && stage == GlslCompiler.Stage.FRAGMENT) {
            // Declared immediately after the version so it is in scope for every function, and named so it cannot
            // collide with a shader's own identifier.
            rewritten.add(versionIndex + 1, "out vec4 outlandsFragColor;");
        }
        versionIndex = injectFixedFunctionBuiltins(rewritten, versionIndex, source, stage, terrainAttributes);
        if (glClipDepth && stage == GlslCompiler.Stage.VERTEX) {
            remapClipDepth(rewritten);
        }
        int effectiveVersion = version < 140 ? 450 : version;
        return String.join("\n", bindPlainSamplers(
                wrapPlainUniforms(rewritten, versionIndex, effectiveVersion, shared), effectiveVersion));
    }

    /**
     * The plain uniform declarations a source makes, as the block members they would be.
     *
     * <p>Samplers are not members - they are texture bindings of their own - and a uniform of a type the shader
     * declared itself is refused here rather than in a block that cannot hold it.</p>
     *
     * @return the declarations, in the order the source makes them, without duplicates
     */
    private static List<String> plainUniforms(String source) {
        List<String> declarations = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (source == null) {
            return declarations;
        }
        for (String line : source.split("\n", -1)) {
            String member = plainUniformMember(line);
            if (member == null) {
                continue;
            }
            String name = identifierOf(member);
            if (names.contains(name)) {
                continue;
            }
            names.add(name);
            declarations.add(member);
        }
        return declarations;
    }

    /**
     * A program's uniform declarations, both stages' together, in the order the block will have them.
     *
     * <p>The vertex stage's first, then whatever the fragment stage adds. The order has to be the same in both
     * stages - the block's offsets follow it - and the first declaration of a name wins, so a name the two stages
     * declare with different types is a compile error rather than two members of one name.</p>
     */
    public static List<String> sharedUniforms(String vertexSource, String fragmentSource) {
        List<String> declarations = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (String source : new String[] {vertexSource, fragmentSource}) {
            for (String member : plainUniforms(source)) {
                String name = identifierOf(member);
                if (names.contains(name)) {
                    continue;
                }
                names.add(name);
                declarations.add(member);
            }
        }
        return declarations;
    }

    /**
     * Gives every sampler in set 1 a binding of its own, unless the source already chose one.
     *
     * <p><b>Why an unbound sampler is a program that cannot be built.</b> {@code shaderc} is asked to auto-bind
     * uniforms, and it does - per module, numbering from 0 in the set it was given. The uniform block this class
     * synthesises takes set 0 binding 0, so a stage that declares only samplers puts its first one on that same
     * binding, and the pipeline is refused with "a block and a sampler both at set 0 binding 0". The stage that made
     * the block is a different module, so nothing inside either module can see the collision.</p>
     *
     * <p><b>Why set 1.</b> It is the convention the game's own post-processing shaders already write by hand, and the
     * one the render API documents for mods: the block in set 0, the samplers in set 1. Following it here means a
     * mod's plain {@code uniform sampler2D Albedo;} ends up where a mod that wrote the qualifier would have put
     * it.</p>
     *
     * <p><b>Why below 4.20 is left alone.</b> A {@code layout} qualifier on a sampler is only legal from 4.20, and a
     * source that said {@code #version 150} keeps its version. Those sources have no explicit binding on their block
     * either, so the compiler's numbering assigns the two kinds distinct bindings and there is nothing to collide
     * with.</p>
     */
    private static List<String> bindPlainSamplers(List<String> lines, int effectiveVersion) {
        if (effectiveVersion < 420) {
            return lines;
        }
        java.util.BitSet taken = new java.util.BitSet();
        for (String line : lines) {
            SamplerDeclaration declaration = samplerDeclaration(line);
            if (declaration != null && declaration.binding() >= 0 && declaration.set() == 1) {
                taken.set(declaration.binding());
            }
        }
        List<String> bound = new ArrayList<>(lines);
        int next = 0;
        for (int i = 0; i < bound.size(); i++) {
            String line = bound.get(i);
            SamplerDeclaration declaration = samplerDeclaration(line);
            if (declaration == null || declaration.binding() >= 0) {
                continue;
            }
            while (taken.get(next)) {
                next++;
            }
            taken.set(next);
            int indent = 0;
            while (indent < line.length() && Character.isWhitespace(line.charAt(indent))) {
                indent++;
            }
            bound.set(i, line.substring(0, indent) + "layout(set = 1, binding = " + next + ") "
                    + line.substring(indent));
            next++;
        }
        return bound;
    }

    /** One sampler declaration: where its qualifier ends, and the set and binding it already states, if any. */
    private record SamplerDeclaration(int set, int binding) {}

    /**
     * The sampler declaration on this line, or null when the line declares something else.
     *
     * <p>Recognised by the type rather than by "a line starting with uniform", because a sampler may carry a
     * qualifier of its own: {@code layout(binding = 3) uniform sampler2D Albedo;} is a declaration a shader pack
     * writes.</p>
     */
    private static SamplerDeclaration samplerDeclaration(String line) {
        String trimmed = line.trim();
        int uniform = indexOfWord(trimmed, "uniform");
        if (uniform < 0) {
            return null;
        }
        String after = trimmed.substring(uniform + "uniform".length()).trim();
        if (!after.startsWith("sampler")) {
            return null;
        }
        String qualifier = trimmed.substring(0, uniform);
        return new SamplerDeclaration(qualifierValue(qualifier, "set"), qualifierValue(qualifier, "binding"));
    }

    /** The {@code name = 12} value inside a qualifier, or -1 when the qualifier does not state it. */
    private static int qualifierValue(String qualifier, String name) {
        int at = indexOfWord(qualifier, name);
        if (at < 0) {
            return -1;
        }
        int i = at + name.length();
        while (i < qualifier.length() && Character.isWhitespace(qualifier.charAt(i))) {
            i++;
        }
        if (i >= qualifier.length() || qualifier.charAt(i) != '=') {
            return -1;
        }
        i++;
        StringBuilder digits = new StringBuilder(3);
        while (i < qualifier.length()) {
            char c = qualifier.charAt(i);
            if (!Character.isDigit(c)) {
                break;
            }
            digits.append(c);
            i++;
        }
        return digits.isEmpty() ? -1 : Integer.parseInt(digits.toString());
    }

    /** Where {@code word} starts in {@code text} as a whole identifier, or -1. */
    private static int indexOfWord(String text, String word) {
        int from = 0;
        while (true) {
            int at = text.indexOf(word, from);
            if (at < 0) {
                return -1;
            }
            boolean before = at == 0 || !Character.isJavaIdentifierPart(text.charAt(at - 1));
            int end = at + word.length();
            boolean after = end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
            if (before && after) {
                return at;
            }
            from = at + 1;
        }
    }

    /**
     * Built-in function names that a GL-era shader is free to use as a variable.
     *
     * <p><b>Why this has to be renamed rather than worked around.</b> In GLSL 1.20 there is no {@code texture()}
     * function - sampling is {@code texture2D()} - so {@code uniform sampler2D texture;} is legal and common. The
     * rewrite turns every {@code texture2D} call into {@code texture}, and in 1.50 that name is a built-in function
     * which the shader's own variable then shadows: "can't use function syntax on variable". Measured: every one of
     * Immersive Intelligence's eight fragment stages declares a sampler called {@code texture}, and all eight failed
     * to compile for this reason before the rename.</p>
     */
    private static final List<String> FUNCTION_NAMES_A_SHADER_MAY_DECLARE = List.of("texture", "textureProj");

    /**
     * Renames a variable that shadows a built-in function the rewrite emits.
     *
     * <p>Only declarations are looked for - {@code sampler2D texture}, {@code samplerCube textureProj} and the like -
     * so a shader that merely calls {@code texture()} keeps calling it. The rename is applied to the whole source,
     * which is what makes the declaration and every use agree.</p>
     */
    private static int renameShadowingDeclarations(List<String> lines, int versionIndex) {
        List<String> declared = new ArrayList<>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#") || trimmed.startsWith("//")) {
                continue;
            }
            for (String name : FUNCTION_NAMES_A_SHADER_MAY_DECLARE) {
                // A declaration ends in the name followed by ; , [ or = - not a call, which would have ( after it.
                if (java.util.regex.Pattern.compile("\\bsampler\\w*\\s+" + name + "\\s*[;\\[=]").matcher(line).find()
                        && !declared.contains(name)) {
                    declared.add(name);
                }
            }
        }
        if (declared.isEmpty()) {
            return versionIndex;
        }
        List<String> renamed = new ArrayList<>(declared.size());
        for (String name : declared) {
            renamed.add("outlands_" + name);
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.trim().startsWith("#")) {
                continue;
            }
            boolean[] inBlockComment = {false};
            lines.set(i, rewriteIdentifiers(line, declared, renamed, inBlockComment));
        }
        net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                "a shader variable named " + String.join(", ", declared),
                "GLSL 1.50 has a built-in function of that name, so the variable is renamed to outlands_<name> -"
                        + " in GLSL 1.20 the name was free, and a shader that kept it would shadow the sampling"
                        + " function the rewrite emits");
        return versionIndex;
    }

    /**
     * Gives a shader written against the fixed-function pipeline the built-ins it reads.
     *
     * <p><b>Why macros.</b> The names are built-in variables in GLSL 1.20 and do not exist at all in 1.50, so they can
     * be defined as macros that redirect every use - declaration and read alike - without the rewrite having to
     * understand where in the source they appear. {@code gl_TexCoord[1].st} becomes {@code outlandsTexCoord[1].st} and
     * keeps working, which a textual substitution of the whole expression could not promise.</p>
     *
     * <p><b>The interface between the stages.</b> {@code gl_TexCoord[]} and {@code gl_Color} are one variable in GL and
     * two declarations here: an {@code out} in the vertex stage and an {@code in} in the fragment stage, under the same
     * names, so a program built from one of each links. The vertex stage fills them from the canonical attributes
     * before calling the shader's own {@code main}, which is why that function is renamed - GL's rule is that the
     * fixed-function pipeline supplies the texcoords and colour, and a shader that assigns them itself overwrites the
     * default.</p>
     *
     * <p><b>The matrix.</b> {@code gl_ModelViewProjectionMatrix} is the push constant the stream path already sends
     * with every draw, so a mod's vertex shader gets the same matrix vanilla's does. {@code gl_ModelViewMatrix} has no
     * room in that block - it is 128 bytes and full - so it is mapped to the same matrix and reported: a shader that
     * reads it gets a projection-multiplied value. Measured: the one shader in the pack that uses it writes it to a
     * varying no fragment stage reads.</p>
     *
     * @return the index of the version line after the insertions, which the caller uses to place the uniform block
     */
    private static int injectFixedFunctionBuiltins(List<String> lines, int versionIndex, String source,
                                                   GlslCompiler.Stage stage, boolean terrainAttributes) {
        boolean vertex = stage == GlslCompiler.Stage.VERTEX;
        List<String> inject = new ArrayList<>();
        if (vertex) {
            if (containsWord(source, "ftransform") || containsWord(source, "gl_Vertex")
                    || containsWord(source, "gl_Color")
                    || containsWord(source, "gl_MultiTexCoord0") || containsWord(source, "gl_MultiTexCoord1")
                    || containsWord(source, "gl_ModelViewProjectionMatrix")
                    || containsWord(source, "gl_ModelViewMatrix")
                    || containsWord(source, "gl_NormalScale")) {
                if (terrainAttributes) {
                    // The compact terrain vertex, field for field (TerrainVertexFormat): 3x int16 relative position at
                    // 1/512 of a block plus two packed light values in the fourth int16, then u16 unorm uv, then u8
                    // unorm baked colour. The chunk's offset from the camera rides in the push constant, because a
                    // per-chunk draw is what a program-bearing layer gets - there is no instance id to index a chunk
                    // table with.
                    inject.add("layout(location = 0) in ivec4 outlandsVertexLight;");
                    inject.add("layout(location = 1) in vec2 outlandsUv;");
                    inject.add("layout(location = 2) in vec4 outlandsVertexColor;");
                } else {
                    inject.add("layout(location = 0) in vec4 outlandsVertex;");
                    inject.add("layout(location = 1) in vec4 outlandsVertexColor;");
                    inject.add("layout(location = 2) in vec2 outlandsUv;");
                    inject.add("layout(location = 3) in vec2 outlandsLightmap;");
                }
                // The same push constant the stream shader declares, at the same offset: the backend sends one matrix
                // with every draw and both shaders read it.
                if (terrainAttributes) {
                    // 64 of the block's 128 bytes, as the stream path uses them, plus 16 for the chunk offset. The
                    // pipeline layout declares one 128-byte range, so a larger block inside it is compatible.
                    inject.add("layout(push_constant) uniform OutlandsFfpMatrices {"
                            + " mat4 outlandsMvp; vec4 outlandsChunkOffset; };");
                    inject.add("#define gl_Vertex (vec4(vec3(outlandsVertexLight.xyz) / 512.0"
                            + " + outlandsChunkOffset.xyz, 1.0))");
                } else {
                    inject.add("layout(push_constant) uniform OutlandsFfpMatrices { mat4 outlandsMvp; };");
                    inject.add("#define gl_Vertex outlandsVertex");
                }
                inject.add("#define gl_Color outlandsVertexColor");
                // The stream path has no normal attribute or normal matrix, so fixed-function normal scale is the
                // identity. Twilight Forest forwards this built-in through a varying; leaving it undeclared made
                // seven of its shader programs fail before the linker could run.
                inject.add("#define gl_NormalScale 1.0");
                // Both multi-texture coordinates are the *interpolated varyings*, not the attributes: the lightmap
                // attribute is a 16-bit unorm carrying a 0..240 coordinate, and GL hands a shader the raw number.
                // Sampling the normalised one instead put every such lookup in the lightmap's darkest texel - which
                // is how a magazine drawn with one of Immersive Intelligence's shaders came out solid black.
                inject.add("#define gl_MultiTexCoord0 outlandsTexCoord[0]");
                inject.add("#define gl_MultiTexCoord1 outlandsTexCoord[1]");
                inject.add("#define gl_ModelViewProjectionMatrix outlandsMvp");
                // GLSL 1.20's own shorthand for the same thing, and journeymap's vertex shader uses it.
                inject.add("#define ftransform() (outlandsMvp * outlandsVertex)");
                if (containsWord(source, "gl_ModelViewMatrix")) {
                    if (containsWord(source, "gl_ModelViewProjectionMatrix")) {
                        // Both are defined, so one of them would be redefined: the approximation gets its own name and
                        // its own define order.
                        inject.add("#undef gl_ModelViewProjectionMatrix");
                        inject.add("#define gl_ModelViewProjectionMatrix outlandsMvp");
                    }
                    inject.add("#define gl_ModelViewMatrix outlandsMvp");
                    net.minecraftforge.client.render.state.backend.FrameStates.reportSkippedOnce(
                            "gl_ModelViewMatrix in a mod shader",
                            "the push constant block is 128 bytes and full, so the model-view matrix is approximated by"
                                    + " the model-view-projection one; a shader that reads it gets a projected value");
                }
                // The vertex stage may also *write* these, which GL allows: a shader assigns gl_TexCoord and
                // gl_FrontColor itself and its values win, because the attributes are only the defaults. Without the
                // aliases such a shader failed to compile at all - "gl_TexCoord: undeclared identifier" - which is a
                // hard failure rather than a wrong picture.
                inject.add("#define gl_TexCoord outlandsTexCoord");
                inject.add("#define gl_FrontColor outlandsFfpColor");
                inject.add("out vec4 outlandsTexCoord[2];");
                inject.add("out vec4 outlandsFfpColor;");
                lines.addAll(versionIndex + 1, inject);
                versionIndex += inject.size();
                // The shader's own entry point runs after the defaults are filled, so a shader that assigns
                // gl_TexCoord itself still wins.
                if (renameMain(lines)) {
                    lines.add("");
                    lines.add("void main() {");
                    lines.add("    outlandsTexCoord[0] = vec4(outlandsUv, 0.0, 1.0);");
                    if (terrainAttributes) {
                        // The packed light bytes, handed over as the raw 0..240 GL coordinates. They are the low and
                        // high halves of the fourth int16, so this is a mask and a shift rather than a
                        // normalization - the same reason the attribute form is multiplied by 65535 below.
                        lines.add("    outlandsTexCoord[1] = vec4(float(outlandsVertexLight.w & 0xFF),"
                                + " float((outlandsVertexLight.w >> 8) & 0xFF), 0.0, 1.0);");
                    } else {
                        lines.add("    outlandsTexCoord[1] = vec4(outlandsLightmap * 65535.0, 0.0, 1.0);");
                    }
                    lines.add("    outlandsFfpColor = outlandsVertexColor;");
                    lines.add("    outlandsMain();");
                    lines.add("}");
                }
            }
        } else if (containsWord(source, "gl_TexCoord") || containsWord(source, "gl_Color")) {
            inject.add("in vec4 outlandsTexCoord[2];");
            inject.add("in vec4 outlandsFfpColor;");
            inject.add("#define gl_TexCoord outlandsTexCoord");
            inject.add("#define gl_Color outlandsFfpColor");
            lines.addAll(versionIndex + 1, inject);
            versionIndex += inject.size();
        }
        return versionIndex;
    }

    /**
     * Renames the shader's own {@code main} so a wrapper can call it.
     *
     * @return whether a definition was found; without one there is nothing to wrap
     */
    private static boolean renameMain(List<String> lines) {
        return renameMain(lines, "outlandsMain");
    }

    private static boolean renameMain(List<String> lines, String name) {
        java.util.regex.Pattern definition = java.util.regex.Pattern.compile("\\bvoid\\s+main\\s*\\(");
        for (int i = 0; i < lines.size(); i++) {
            java.util.regex.Matcher matcher = definition.matcher(lines.get(i));
            if (matcher.find()) {
                lines.set(i, matcher.replaceFirst("void " + name + "("));
                return true;
            }
        }
        return false;
    }

    /**
     * Turns GL's clip depth into Vulkan's, for a vertex shader that computes its own {@code gl_Position}.
     *
     * <p><b>Why the shader and not the matrix.</b> The stream path converts the matrix it owns: its third row becomes
     * half the sum of the third and fourth, which is {@code z' = (z + w) / 2}, and a shader that reads that
     * push-constant matrix needs nothing here. A shader that brings its own matrix has nothing the backend can
     * convert, and Vulkan's viewport maps {@code z / w} straight into the depth range. GL's {@code [-1, 1]} would
     * therefore land in {@code [-1, 1]}: the half below zero is clipped, and the rest compares against the terrain
     * as if it were about twice as close - a picture with no way to tell it apart from a wrong matrix.</p>
     *
     * <p><b>Why a wrapper.</b> {@code gl_Position} is written by the shader's own code, in {@code main} or in
     * anything {@code main} calls, so the conversion has to happen after the entry point has run. The entry point in
     * force is renamed and called from a new one: the fixed-function wrapper's when the source used those built-ins
     * (it already renamed the shader's own), the shader's own otherwise. Its name is its own, because in that first
     * case {@code outlandsMain} is already taken.</p>
     */
    private static void remapClipDepth(List<String> lines) {
        if (!renameMain(lines, "outlandsClipMain")) {
            // No entry point: there is nothing to wrap, and the compiler's own error about a missing main is the
            // useful one.
            return;
        }
        lines.add("");
        lines.add("void main() {");
        lines.add("    outlandsClipMain();");
        lines.add("    gl_Position.z = gl_Position.z * 0.5 + gl_Position.w * 0.5;");
        lines.add("}");
    }

    /**
     * Moves plain uniforms into a block and redirects their uses through it.
     *
     * <p>This is the rewrite that makes the game's shaders compile at all: glslang refuses "non-opaque uniforms
     * outside a block" when the target is Vulkan, and {@code uniform mat4 ModelViewMat;} is exactly that. The block is
     * not given an explicit binding - the compiler assigns one along with everything else, which is what keeps this
     * from having to know the pipeline layout.</p>
     */
    private static List<String> wrapPlainUniforms(List<String> lines, int versionIndex, int effectiveVersion,
                                                   List<String> shared) {
        List<String> members = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<String> kept = new ArrayList<>(lines.size());

        for (String line : lines) {
            String member = plainUniformMember(line);
            if (member == null) {
                kept.add(line);
                continue;
            }
            members.add(member);
            names.add(identifierOf(member));
        }
        // The block's members are the program's, not this stage's: the two stages share one descriptor, and a member
        // of one stage at an offset the other stage reads is how a fragment's colour ends up in a vertex's matrix.
        List<String> blockMembers = shared.isEmpty() ? members : shared;
        if (blockMembers.isEmpty()) {
            return kept;
        }

        // Rewrite uses. Declarations are already gone, so every remaining occurrence is a read.
        List<String> prefixed = new ArrayList<>(names.size());
        for (String name : names) {
            prefixed.add(UNIFORM_BLOCK + "." + name);
        }
        for (int i = 0; i < kept.size(); i++) {
            String line = kept.get(i);
            if (line.trim().startsWith("#")) {
                continue;
            }
            boolean[] inBlockComment = {false};
            kept.set(i, rewriteIdentifiers(line, names, prefixed, inBlockComment));
        }

        List<String> block = new ArrayList<>();
        // An explicit binding is only legal from 4.20, and a source that declared 1.50 keeps its version - so a shader
        // that came in as 150 gets the block without one and lets shaderc assign it, which is what the compiler is
        // asked to do anyway. Measured: journeymap's post-processing shaders are 1.50 and were rejected for exactly
        // this.
        block.add((effectiveVersion >= 420 ? "layout(binding = 0) " : "") + "uniform " + UNIFORM_BLOCK_TYPE + " {");
        for (String member : blockMembers) {
            block.add("    " + member + ";");
        }
        block.add("} " + UNIFORM_BLOCK + ";");
        kept.addAll(versionIndex + 1, block);
        return kept;
    }

    /** The declaration text of a plain uniform on this line, or null when the line is not one. */
    private static String plainUniformMember(String line) {
        String trimmed = line.trim();
        if (!trimmed.startsWith("uniform ")) {
            return null;
        }
        String rest = trimmed.substring("uniform ".length()).trim();
        // A trailing comment would end up inside the block member, where its ';' is part of the comment and the
        // declaration never closes. Immersive Intelligence's alpha stage writes "uniform float alpha;// Passed in by
        // callback", which is what surfaced this.
        int comment = rest.indexOf("//");
        if (comment >= 0) {
            rest = rest.substring(0, comment).trim();
        }
        if (rest.endsWith(";")) {
            rest = rest.substring(0, rest.length() - 1).trim();
        }
        // An initialiser is legal on a GL uniform and illegal on a block member, and the value comes from the
        // buffer anyway. Vanilla uses them: "uniform float MosaicSize = 1.0;" appears in overlay.fsh.
        int equals = rest.indexOf('=');
        if (equals >= 0) {
            rest = rest.substring(0, equals).trim();
        }
        String[] parts = rest.split("\\s+");
        if (parts.length < 2) {
            return null;
        }
        String type = parts[0];
        if (type.startsWith("sampler") || type.startsWith("image") || type.equals("atomic_uint")) {
            return null;
        }
        // Everything after the type is the declarator: name, and possibly an array size.
        String declarator = rest.substring(type.length()).trim();
        if (declarator.isEmpty() || !Character.isJavaIdentifierStart(declarator.charAt(0))) {
            return null;
        }
        if (!BUILTIN_TYPES.contains(type)) {
            // A uniform of a type the shader declared itself - a struct, almost always. The block this uniform would
            // go into is emitted at the top of the source, before the shader's own declarations, so the member would
            // name a type that does not exist yet and the compiler's answer would be a syntax error about a name it
            // has never heard of. The shader is refused by name here instead: the reason says which uniform and which
            // type, and a shader that reads it can fix it.
            throw new IllegalArgumentException("the uniform '" + declarator + "' has the type '" + type
                    + "', which is not a type this renderer's uniform block can hold: the block is emitted before the"
                    + " shader's own declarations, so a member of a type the shader declares itself would name a type"
                    + " that does not exist yet");
        }
        return type + " " + declarator;
    }

    private static String identifierOf(String member) {
        String declarator = member.substring(member.indexOf(' ') + 1);
        int end = 0;
        while (end < declarator.length() && Character.isJavaIdentifierPart(declarator.charAt(end))) {
            end++;
        }
        return declarator.substring(0, end);
    }

    /** Replaces whole-word occurrences of {@code names} with {@code block.name}, outside comments. */
    /**
     * Rewrites whole identifiers, leaving comments alone.
     *
     * @param names        the identifiers to replace
     * @param replacements what each becomes, in the same order - the uniform block prefix for the uniform rewrite,
     *                     a new name for the shadowing rename
     */
    private static String rewriteIdentifiers(String line, List<String> names, List<String> replacements,
                                             boolean[] inBlockComment) {
        StringBuilder out = new StringBuilder(line.length() + 16);
        int i = 0;
        while (i < line.length()) {
            if (inBlockComment[0]) {
                int end = line.indexOf("*/", i);
                if (end < 0) {
                    out.append(line, i, line.length());
                    return out.toString();
                }
                out.append(line, i, end + 2);
                i = end + 2;
                inBlockComment[0] = false;
                continue;
            }
            if (line.startsWith("/*", i)) {
                inBlockComment[0] = true;
                out.append("/*");
                i += 2;
                continue;
            }
            if (line.startsWith("//", i)) {
                out.append(line, i, line.length());
                return out.toString();
            }
            if (Character.isJavaIdentifierStart(line.charAt(i))) {
                int start = i;
                while (i < line.length() && Character.isJavaIdentifierPart(line.charAt(i))) {
                    i++;
                }
                String word = line.substring(start, i);
                int at = names.indexOf(word);
                out.append(at >= 0 ? replacements.get(at) : word);
            } else {
                out.append(line.charAt(i));
                i++;
            }
        }
        inBlockComment[0] = false;
        return out.toString();
    }

    /** Whether {@code word} appears as a whole identifier, outside comments. */
    private static boolean containsWord(String source, String word) {
        boolean[] inBlockComment = {false};
        for (String line : source.split("\n", -1)) {
            String rewritten = rewriteCode(line, GlslCompiler.Stage.FRAGMENT, inBlockComment);
            int from = 0;
            while (true) {
                int at = rewritten.indexOf(word, from);
                if (at < 0) {
                    break;
                }
                boolean startOk = at == 0 || !Character.isJavaIdentifierPart(rewritten.charAt(at - 1));
                int end = at + word.length();
                boolean endOk = end >= rewritten.length() || !Character.isJavaIdentifierPart(rewritten.charAt(end));
                if (startOk && endOk) {
                    return true;
                }
                from = end;
            }
        }
        return false;
    }

    private static int parseVersion(String directive) {
        String[] parts = directive.substring("#version".length()).trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[0]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Rewrites the code on one line, leaving comments alone.
     *
     * <p>A line is split at its first {@code //}, and the code half is rewritten. Block comments are tracked across
     * lines, because a word like {@code varying} in a licence header is not a declaration and rewriting it would
     * corrupt the source that gets reported in a compile error.</p>
     */
    private static String rewriteCode(String line, GlslCompiler.Stage stage, boolean[] inBlockCommentState) {
        StringBuilder out = new StringBuilder(line.length());
        boolean inBlockComment = inBlockCommentState[0];
        int i = 0;
        while (i < line.length()) {
            if (inBlockComment) {
                int end = line.indexOf("*/", i);
                if (end < 0) {
                    out.append(line, i, line.length());
                    inBlockCommentState[0] = true;
                    return out.toString();
                }
                out.append(line, i, end + 2);
                i = end + 2;
                inBlockComment = false;
                continue;
            }
            if (line.startsWith("/*", i)) {
                inBlockComment = true;
                out.append("/*");
                i += 2;
                continue;
            }
            if (line.startsWith("//", i)) {
                out.append(line, i, line.length());
                inBlockCommentState[0] = false;
                return out.toString();
            }
            // Consume one identifier or a single character, so replacements only ever land on whole words.
            int start = i;
            if (Character.isJavaIdentifierStart(line.charAt(i))) {
                while (i < line.length() && Character.isJavaIdentifierPart(line.charAt(i))) {
                    i++;
                }
                out.append(replaceWord(line.substring(start, i), stage));
            } else {
                out.append(line.charAt(i));
                i++;
            }
        }
        inBlockCommentState[0] = false;
        return out.toString();
    }

    private static String replaceWord(String word, GlslCompiler.Stage stage) {
        return switch (word) {
            case "attribute" -> stage == GlslCompiler.Stage.VERTEX ? "in" : word;
            case "varying" -> stage == GlslCompiler.Stage.VERTEX ? "out" : "in";
            case "gl_FragColor" -> "outlandsFragColor";
            // The whole GLSL 1.20 sampling family, not just the two the game uses: 1.50 has one overloaded
            // texture() and no name with a dimension in it, so texture1D/texture3D become constructor calls to the
            // compiler and are rejected. Measured: LibrarianLib's blur samples a 1D kernel with texture1D.
            case "texture1D", "texture2D", "texture3D", "textureCube", "shadow1D", "shadow2D" -> "texture";
            case "texture1DProj", "texture2DProj", "texture3DProj", "shadow1DProj", "shadow2DProj" -> "textureProj";
            case "texture1DLod", "texture2DLod", "texture3DLod", "textureCubeLod" -> "textureLod";
            case "texture1DProjLod", "texture2DProjLod", "texture3DProjLod" -> "textureProjLod";
            default -> word;
        };
    }
}
