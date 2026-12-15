package net.minecraftforge.client.render.shader;

import net.minecraftforge.client.render.vulkan.shader.GlslCompiler;
import net.minecraftforge.client.render.vulkan.shader.GlslPreprocessor;
import net.minecraftforge.client.render.vulkan.shader.SpirvReflection;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The GL shader objects the game builds, kept as SPIR-V modules and uniform buffers.
 *
 * <p><b>Why a facade instead of a translation of every call.</b> The game's shader layer is written against the GL 2.0
 * object model: create a shader, give it source, compile it, attach it to a program, link, then look uniforms up by
 * name and write them. None of that has an equivalent in Vulkan, which wants modules prepared ahead of time and a
 * descriptor set per program. This class keeps the object model - it is what the game talks to - and defers only the
 * two things that need a device: turning a linked program into pipelines, and drawing with it.</p>
 *
 * <p><b>Compilation is GLSL to SPIR-V, here and now.</b> Sources arrive as strings, so they are brought forward by
 * {@link GlslPreprocessor} and compiled by {@link GlslCompiler}. The game's own programs are also precompiled into the
 * resources; a caller that has a module already never reaches the compiler.</p>
 *
 * <p><b>Names come back from the module, not from the source.</b> {@code glGetUniformLocation} is answered by the
 * SPIR-V's own name table through {@link SpirvReflection}, so it agrees with what the driver would have compiled
 * rather than with what a text scan of the GLSL expected.</p>
 *
 * <p><b>No GL, no exception.</b> Compiling a shader that does not compile is a normal event with a log attached, and
 * the status call reports it; that is what GL does and what the game checks. Throwing here would turn a bad mod shader
 * into a crash.</p>
 */
public final class GlShaders {

    private static final Logger LOGGER = LogManager.getLogger("Outlands|render");

    // GL constants, spelled out because this class answers GL's questions.
    public static final int VERTEX_SHADER = 35633;
    public static final int FRAGMENT_SHADER = 35632;
    /** A compute stage. GL 4.3 has one; 1.12 never asks for one, so the compute path is the render API's own. */
    public static final int COMPUTE_SHADER = 37305;
    public static final int COMPILE_STATUS = 35713;
    public static final int LINK_STATUS = 35714;
    /** {@code GL_OBJECT_VALIDATE_STATUS_ARB}. */
    public static final int VALIDATE_STATUS = 35715;
    /** {@code GL_OBJECT_INFO_LOG_LENGTH_ARB}. */
    public static final int INFO_LOG_LENGTH = 35716;

    /** One shader object: a stage's source, and its module once compiled. */
    public record Shader(int id, int glType, String source, byte[] spirv, String log,
                         boolean fixedFunctionMatrix, boolean glClipDepth, List<String> sharedUniforms) {

        /** A shader of the shim lane: whatever matrix it reads was converted by the backend that wrote it. */
        public Shader(int id, int glType, String source, byte[] spirv, String log, boolean fixedFunctionMatrix) {
            this(id, glType, source, spirv, log, fixedFunctionMatrix, false, List.of());
        }

        public Shader(int id, int glType, String source, byte[] spirv, String log,
                      boolean fixedFunctionMatrix, boolean glClipDepth) {
            this(id, glType, source, spirv, log, fixedFunctionMatrix, glClipDepth, List.of());
        }

        public Shader {
            sharedUniforms = List.copyOf(sharedUniforms);
        }

        public boolean compiled() {
            return spirv != null;
        }
    }

    /**
     * One addressable uniform.
     *
     * <p>A sampler is a texture binding; anything else is bytes at an offset in the program's block. That is the whole
     * distinction: Vulkan has no scalar uniforms, so a {@code glUniform4f} becomes a write into a fixed-size block at
     * the offset the compiler chose.</p>
     *
     * @param size        the member's size in bytes, padding included: std140 rounds array elements and matrix columns
     *                    up to 16 bytes, so this is not the same as the sum of the floats it holds
     * @param arrayStride the distance between array elements inside the block, or 0 when this is not an array - which
     *                    is what a writer needs to place the second element and cannot derive from the packed size
     */
    public record Uniform(int location, String name, boolean sampler, int offset, int size, int arrayStride,
                          int descriptorSet, int binding) {}

    /** One linked program: its stages, their interface, and the bytes the game has written into its uniforms. */
    public static final class Program {
        private final int id;
        private final List<Integer> stages = new ArrayList<>();
        private final Map<String, Integer> attributeLocations = new LinkedHashMap<>();
        private final List<Uniform> uniforms = new ArrayList<>();
        private final Map<String, Uniform> uniformsByName = new LinkedHashMap<>();
        private byte[] blockBytes = new byte[0];
        /** The fixed-function vertex stage, for a program that only has a fragment stage. */
        private byte[] syntheticVertex;
        private int blockBinding;
        private int blockSet;
        /** The samplers, ordered by set and binding: the order a descriptor set's bindings are written in. */
        private List<Uniform> samplerUniforms = List.of();
        /** The vertex stage's input locations, ascending: what the pipeline's vertex input has to cover. */
        private int[] vertexInputLocations = new int[0];
        /**
         * The texture unit each sampler was last pointed at, by uniform name.
         *
         * <p>{@code glUniform1i} on a sampler does not write shader state - it says which texture unit the sampler
         * reads - so it cannot go into the uniform block. The backend resolves the unit to the texture bound there
         * when it builds the draw.</p>
         */
        private final Map<String, Integer> samplerUnits = new LinkedHashMap<>();
        private String log = "";
        private boolean linked;
        /**
         * The shader storage blocks the program declared.
         *
         * <p>Kept apart from {@link #blockBytes()}: a uniform block is filled by the caller's values, a storage block
         * is a buffer the caller hands over whole, and the two are different descriptor types.</p>
         */
        private final List<SpirvReflection.Block> storageBlocks = new ArrayList<>();

        /** The storage blocks this program reads or writes, deduplicated by (set, binding). */
        public List<SpirvReflection.Block> storageBlocks() {
            java.util.LinkedHashMap<Long, SpirvReflection.Block> unique = new java.util.LinkedHashMap<>();
            for (SpirvReflection.Block block : storageBlocks) {
                unique.putIfAbsent(((long) block.set() << 32) | (block.binding() & 0xFFFFFFFFL), block);
            }
            return List.copyOf(unique.values());
        }

        Program(int id) {
            this.id = id;
        }

        public int id() {
            return id;
        }

        public boolean linked() {
            return linked;
        }

        public String log() {
            return log;
        }

        public List<Integer> stages() {
            return stages;
        }

        /** name -> attribute index, as the game asked for it. */
        public Map<String, Integer> attributeLocations() {
            return attributeLocations;
        }

        public List<Uniform> uniforms() {
            return uniforms;
        }

        public Uniform uniform(String name) {
            return uniformsByName.get(name);
        }

        public int blockSet() {
            return blockSet;
        }

        public int blockBinding() {
            return blockBinding;
        }

        /** The uniform block's bytes: what the game has written through glUniform*, laid out as the module expects. */
        public byte[] blockBytes() {
            return blockBytes;
        }

        /** The block's size in bytes, which is the range a uniform buffer binding has to cover. */
        public int blockSize() {
            return blockBytes.length;
        }

        /** Whether the program declares a uniform block at all. A fragment-only program that samples says no. */
        public boolean hasBlock() {
            return blockBytes.length > 0;
        }

        /**
         * The samplers, ordered by set and binding.
         *
         * <p>Ordered rather than declared because that is the order a pipeline layout's bindings appear in, and a
         * descriptor set written in a different order binds the wrong image to the wrong name - silently, since every
         * binding is a texture. This is the list the backend builds its descriptor set from.</p>
         */
        public List<Uniform> samplerUniforms() {
            return samplerUniforms;
        }

        /**
         * The locations the vertex stage reads from the vertex buffer, ascending and without duplicates.
         *
         * <p>GL never had to ask this: {@code glVertexPointer} and friends defined the layout at draw time, and an
         * attribute the shader did not read was simply not fetched. Vulkan bakes the vertex input into the pipeline, so
         * the declared inputs are what the pipeline has to provide - and a program that reads a location the
         * normalised stream has no attribute for has to be rejected rather than fed something arbitrary.</p>
         */
        public int[] vertexInputLocations() {
            return vertexInputLocations;
        }

        /**
         * The stages this program linked with, by GL type.
         *
         * <p><b>A snapshot, not a lookup.</b> GL's rule is that a linked program's executable is fixed at link time:
         * recompiling an attached shader object changes that object, and the program keeps drawing with what it linked
         * until it is linked again. Reading the live shader here would let a recompile reach a program that was never
         * re-linked - with the old uniform table and the new module, which is the kind of mismatch that draws wrong
         * rather than failing.</p>
         */
        private final Map<Integer, Shader> stageModules = new LinkedHashMap<>();

        /**
         * Whether the vertex stage reads the push-constant matrix.
         *
         * <p>It does when {@link net.minecraftforge.client.render.vulkan.shader.GlslPreprocessor} translated
         * {@code gl_ModelViewProjectionMatrix}/{@code ftransform()}/{@code gl_ModelViewMatrix} for it. That matters to
         * the draw, not to the shader: the block holds the stream's matrix, already negated for Vulkan's clip space,
         * so such a program has to be drawn the way a streamed draw is - with the same viewport flip - or the geometry
         * comes out mirrored across the middle of the screen.</p>
         */
        public boolean usesFixedFunctionMatrix() {
            if (syntheticVertex != null) {
                // A fragment-only program's vertex stage *is* the fixed-function one, so its draws read the push
                // constant whether the mod's own source mentions the matrix or not. Leaving this false is what put a
                // magazine under the gun above it: the shader applied the already-negated matrix and the draw was then
                // flipped a second time.
                return true;
            }
            for (Shader candidate : stageModules.values()) {
                if (candidate.fixedFunctionMatrix()) {
                    return true;
                }
            }
            return false;
        }

        /** The SPIR-V of a stage, or null when the program has no such stage. */
        public byte[] stageModule(int glType) {
            Shader linked = stageModules.get(glType);
            if (linked != null) {
                return linked.spirv();
            }
            // A fragment-only program is legal in GL - the fixed-function pipeline did the vertex processing - so
            // the fixed-function vertex stage stands in for the one the mod never wrote. See FIXED_FUNCTION_VERTEX.
            return glType == VERTEX_SHADER ? syntheticVertex : null;
        }

        /**
         * The GLSL a stage was compiled from, or {@code null} when this program supplies none for that stage.
         *
         * <p>Needed because a module is compiled for one vertex layout: a program drawn over the terrain's compact
         * vertices needs its stages forwarded again with the other prologue, and that can only be done from the
         * source.</p>
         */
        public String stageSource(int glType) {
            Shader shader = stageModules.get(glType);
            return shader == null ? null : shader.source();
        }

        /** The texture unit a sampler reads, or -1 when the game never set one. */
        public int samplerUnit(String samplerName) {
            Integer unit = samplerUnits.get(samplerName);
            return unit == null ? -1 : unit;
        }

        /** Records the texture unit {@code glUniform1i} named for a sampler. */
        void setSamplerUnit(String samplerName, int unit) {
            samplerUnits.put(samplerName, unit);
        }
    }

    /**
     * Shader objects and programs by their GL names.
     *
     * <p>fastutil's primitive-keyed maps, and insertion-ordered: every uniform write resolves a location by walking
     * {@link #PROGRAMS} in the order its programs were linked, so the order is part of the lookup result. A boxed key
     * here is an allocation on a path the game drives once per uniform per draw.</p>
     */
    private static final Int2ObjectMap<Shader> SHADERS = new Int2ObjectLinkedOpenHashMap<>();
    private static final Int2ObjectMap<Program> PROGRAMS = new Int2ObjectLinkedOpenHashMap<>();
    /**
     * One counter for both maps, because GL has one namespace for both.
     *
     * <p>Two counters looked harmless while only vanilla used this class: it creates a program, then its two
     * stages, and never mixes the names up. The ARB entry points the mods use cannot make that distinction -
     * {@code glDeleteObjectARB} and {@code glAttachObjectARB} take a bare name and ask the driver what it is - so
     * with two counters the first shader and the first program are both 1, and a mod's
     * {@code glAttachObjectARB(program, shader)} becomes an object attached to itself. Measured: Immersive
     * Intelligence's {@code TmtTessellator} does exactly that sequence.</p>
     */
    private static int nextObjectId = 1;
    private static int currentProgram;

    private GlShaders() {}

    /**
     * Whether shader objects are answered here instead of by a GL context.
     *
     * <p>The facade keeps GL's object model for both kinds of caller: the game's own shader layer, which reaches GL
     * through {@code OpenGlHelper}, and a mod that hands over GLSL while the game runs. On a GL backend the real
     * driver still answers those calls - this is only the branch for the case where there is no context to ask.</p>
     */
    public static boolean active() {
        return !net.minecraftforge.client.render.RenderBackendSelection.get().isOpenGl();
    }

    /**
     * Creates a shader object.
     *
     * @param glType {@link #VERTEX_SHADER} or {@link #FRAGMENT_SHADER}
     */
    /**
     * {@code glCreateShader} for a shader whose source is a render API program's.
     *
     * <p>It differs from {@link #createShader(int)} in one thing: its {@code gl_Position} is computed from a matrix
     * the mod sent, so its clip depth is GL's and the loader converts it (see
     * {@code GlslPreprocessor.forApi}). A shader made the ordinary way reads the backend's own matrix, which was
     * converted when it was written, and converting again would undo it.</p>
     */
    public static int createApiShader(int glType) {
        return createApiShader(glType, List.of());
    }

    /**
     * Creates a shader of the render API's lane.
     *
     * @param shared the program's uniform declarations, both stages' together: the two stages share one uniform
     *               block, so they have to declare the same members in the same order
     */
    public static int createApiShader(int glType, List<String> shared) {
        if (glType != VERTEX_SHADER && glType != FRAGMENT_SHADER && glType != COMPUTE_SHADER) {
            LOGGER.warn("createApiShader: unsupported shader type {} (only vertex, fragment and compute are"
                    + " implemented)", glType);
            return 0;
        }
        int id = nextObjectId++;
        SHADERS.put(id, new Shader(id, glType, "", null, "", false, true, shared));
        return id;
    }

    public static int createShader(int glType) {
        if (glType != VERTEX_SHADER && glType != FRAGMENT_SHADER && glType != COMPUTE_SHADER) {
            // GL would report an error and return 0. Nothing in the game asks for a geometry or compute stage, and
            // pretending to support one would fail later and less clearly.
            LOGGER.warn("createShader: unsupported shader type {} (only vertex and fragment are implemented)", glType);
            return 0;
        }
        int id = nextObjectId++;
        SHADERS.put(id, new Shader(id, glType, "", null, "", false));
        return id;
    }

    /**
     * Replaces a shader's source, the way {@code glShaderSource} does.
     *
     * <p><b>New text has to be compiled again.</b> The module belongs to the text it was compiled from, so replacing the
     * text drops it and the next {@code glCompileShader} compiles what is there now. Keeping it made a recompile a
     * silent no-op: CodeChickenLib's dynamic shaders hand a new string to a shader object that has already compiled
     * once, and every later {@code glCompileShader} returned immediately, so the object kept the first module forever
     * while reporting a successful compile.</p>
     *
     * <p>Setting the same text again is what a resource reload does, and it keeps the module: a precompiled stage beside
     * the source is still about this text, and dropping it would turn a shipped module into a runtime compile - or into
     * a failure, for the shaders this project replaces with a hand-written module whose source cannot be compiled at
     * all.</p>
     */
    public static void shaderSource(int shader, String source) {
        Shader existing = SHADERS.get(shader);
        if (existing == null) {
            return;
        }
        String text = source == null ? "" : source;
        if (text.equals(existing.source())) {
            return;
        }
        SHADERS.put(shader, new Shader(shader, existing.glType(), text, null, "", false,
                existing.glClipDepth(), existing.sharedUniforms()));
    }

    /**
     * Compiles a shader.
     *
     * <p>A failure is recorded rather than thrown: the game reads the status and prints the log, which is how vanilla
     * reports a broken shader pack, and it must keep going.</p>
     */
    public static void compileShader(int shader) {
        Shader existing = SHADERS.get(shader);
        if (existing == null) {
            return;
        }
        if (existing.compiled()) {
            // A module was attached for this shader: a precompiled one next to the source. Nothing to do.
            return;
        }
        GlslCompiler.Stage stage = switch (existing.glType()) {
            case VERTEX_SHADER -> GlslCompiler.Stage.VERTEX;
            case COMPUTE_SHADER -> GlslCompiler.Stage.COMPUTE;
            default -> GlslCompiler.Stage.FRAGMENT;
        };
        try {
            String forward = existing.glClipDepth()
                    ? GlslPreprocessor.forApi(existing.source(), stage, existing.sharedUniforms())
                    : GlslPreprocessor.forVulkan(existing.source(), stage);
            // Whether this stage reads the push-constant matrix, which decides the clip convention the draw needs:
            // the matrix in the block is the stream's own, already negated for Vulkan, so a shader that uses it must
            // not also be drawn with the program path's opposite viewport flip. Detected on the forwarded source
            // because that is the only place the injected name appears - a mod shader never writes it.
            boolean fixedFunctionMatrix = stage == GlslCompiler.Stage.VERTEX && forward.contains("outlandsMvp");
            byte[] spirv = GlslCompiler.compile(forward, stage, "shader" + shader, true);
            SHADERS.put(shader, new Shader(shader, existing.glType(), existing.source(), spirv, "",
                    fixedFunctionMatrix, existing.glClipDepth(), existing.sharedUniforms()));
        } catch (GlslCompiler.GlslCompileException e) {
            SHADERS.put(shader, new Shader(shader, existing.glType(), existing.source(), null, e.log(), false,
                    existing.glClipDepth(), existing.sharedUniforms()));
            LOGGER.warn("shader {} (type {}) did not compile:\n{}", shader, existing.glType(), e.log());
        } catch (RuntimeException | LinkageError e) {
            // The native compiler missing is not the shader's fault, so it is reported as a failure with a reason
            // rather than as a crash. The game will disable the feature that needed it.
            String reason = "GLSL compiler unavailable: " + e;
            SHADERS.put(shader, new Shader(shader, existing.glType(), existing.source(), null, reason, false,
                    existing.glClipDepth(), existing.sharedUniforms()));
            LOGGER.error("shader {} could not be compiled: {}", shader, reason);
        }
    }

    /** {@code glGetShaderi}: {@link #COMPILE_STATUS} and {@link #INFO_LOG_LENGTH}. */
    public static int shaderStatus(int shader, int parameter) {
        Shader existing = SHADERS.get(shader);
        if (existing == null) {
            return 0;
        }
        return switch (parameter) {
            case COMPILE_STATUS -> existing.compiled() ? 1 : 0;
            case INFO_LOG_LENGTH -> logLength(existing.log());
            default -> 0;
        };
    }

    /**
     * The length GL reports for an info log: the characters plus the terminator, or 0 when there is no log.
     *
     * <p>Answering 0 for a non-empty log is worse than it sounds. Every GLSL loader in the pack - seven of them, all
     * the same {@code ShaderHelper} pattern - asks for this length and then allocates that many bytes for
     * {@code glGetInfoLogARB}. A zero there does not stop them reading the log, it just makes the buffer empty, so a
     * shader that fails to compile reports "error: " and nothing else.</p>
     */
    /**
     * {@link #INFO_LOG_LENGTH} for an object that may be either a shader or a program - ARB names both from one
     * namespace, so the query cannot tell them apart and has to ask both.
     */
    public static int objectLogLength(int object) {
        Shader shader = SHADERS.get(object);
        if (shader != null) {
            return logLength(shader.log());
        }
        Program program = PROGRAMS.get(object);
        return program == null ? 0 : logLength(program.log());
    }

    private static int logLength(String log) {
        return log == null || log.isEmpty() ? 0 : log.length() + 1;
    }

    /**
     * The compiled module of a shader, for the tests that read what a shader says about itself.
     *
     * <p>Public because the tests live in another package: this class is the engine's own, not a mod's API, and the
     * module it holds is the only way to ask what a shader actually became.</p>
     */
    public static byte[] shaderModule(int shader) {
        Shader existing = SHADERS.get(shader);
        return existing == null ? null : existing.spirv();
    }

    public static String shaderLog(int shader) {
        Shader existing = SHADERS.get(shader);
        return existing == null ? "" : existing.log();
    }

    /**
     * Gives a shader object a module that was found beside its source, so {@link #compileShader} adopts it instead of
     * compiling anything.
     *
     * <p>This is what a precompiled module is for: the source is never touched, and the shipped module is what runs.</p>
     */
    public static void attachModule(int shader, byte[] spirv) {
        Shader existing = SHADERS.get(shader);
        if (existing == null || spirv == null) {
            return;
        }
        SHADERS.put(shader, new Shader(shader, existing.glType(), existing.source(), spirv, "",
                existing.fixedFunctionMatrix(), existing.glClipDepth(), existing.sharedUniforms()));
    }

    /**
     * Fails a shader with a reason, without compiling anything.
     *
     * <p>Used when a shipped module turns out to be unusable: the shader reports a compile failure carrying the
     * reason, which is what the game reads and prints. Compiling the GLSL instead would silently override the choice
     * the module's author made.</p>
     */
    public static void failShader(int shader, String reason) {
        Shader existing = SHADERS.get(shader);
        if (existing == null) {
            return;
        }
        SHADERS.put(shader, new Shader(shader, existing.glType(), existing.source(), null, reason, false));
    }

    public static void deleteShader(int shader) {
        SHADERS.remove(shader);
    }

    public static int createProgram() {
        int id = nextObjectId++;
        PROGRAMS.put(id, new Program(id));
        return id;
    }

    public static void attachShader(int program, int shader) {
        Program existing = PROGRAMS.get(program);
        if (existing != null && SHADERS.containsKey(shader) && !existing.stages.contains(shader)) {
            existing.stages.add(shader);
        }
    }

    /** {@code glBindAttribLocation}: recorded, and used when the pipeline is built. */
    public static void bindAttribLocation(int program, int index, CharSequence name) {
        Program existing = PROGRAMS.get(program);
        if (existing != null && name != null) {
            existing.attributeLocations.put(name.toString(), index);
        }
    }

    /**
     * Links a program: compiles nothing, but reads each stage's interface and builds the uniform table.
     *
     * <p>The block's set and binding come from the module's own decorations, which the preprocessor arranged to be 0
     * and 0 for the collected uniforms. Samplers keep the bindings the compiler assigned.</p>
     */
    public static void linkProgram(int program) {
        Program existing = PROGRAMS.get(program);
        if (existing == null) {
            return;
        }
        StringBuilder problems = new StringBuilder();
        List<SpirvReflection.Module> modules = new ArrayList<>();
        // What this link produces, taken from the stages as they are now: a later recompile of a stage object must not
        // reach this program (see stageModules), and a re-link must pick the new text up.
        existing.stageModules.clear();
        existing.syntheticVertex = null;
        for (int stageId : existing.stages) {
            Shader shader = SHADERS.get(stageId);
            if (shader == null) {
                continue;
            }
            if (!shader.compiled()) {
                problems.append("stage ").append(stageId).append(" did not compile\n");
                continue;
            }
            existing.stageModules.putIfAbsent(shader.glType(), shader);
            modules.add(SpirvReflection.reflect(shader.spirv()));
        }
        boolean compute = existing.stageModule(COMPUTE_SHADER) != null;
        if (!modules.isEmpty() && !compute && existing.stageModule(VERTEX_SHADER) == null) {
            // GL allows a program with only a fragment stage: the fixed-function pipeline supplied the vertex
            // processing, and a shader written for that pipeline reads gl_TexCoord/gl_Color, which is exactly what
            // this stage writes. Measured: all seven of Immersive Intelligence's post-processing stages are
            // fragment-only, and without this the frame that drew the gun died with "program N is missing a stage".
            byte[] vertex = fixedFunctionVertex();
            if (vertex != null) {
                existing.syntheticVertex = vertex;
                modules.add(SpirvReflection.reflect(vertex));
                validateSyntheticVertexInterface(existing, problems);
            }
        }
        existing.log = problems.toString();
        if (!problems.isEmpty() || modules.isEmpty()) {
            existing.linked = false;
            if (!problems.isEmpty()) {
                LOGGER.warn("program {} did not link:\n{}", program, existing.log);
            }
            return;
        }

        existing.uniforms.clear();
        existing.uniformsByName.clear();
        int location = 1;
        int blockSize = 0;
        for (SpirvReflection.Module module : modules) {
            for (SpirvReflection.Sampler sampler : module.samplers()) {
                Uniform uniform = new Uniform(location++, sampler.name(), true, 0, 4, 0,
                        sampler.set(), sampler.binding());
                existing.uniforms.add(uniform);
                existing.uniformsByName.put(uniform.name(), uniform);
            }
            for (SpirvReflection.Block block : module.blocks()) {
                if (block.storage()) {
                    // A shader storage block is not the program's uniform block: it is a buffer the caller supplies,
                    // bound as a storage descriptor, and its members are not uniforms anybody sets by name. Treating
                    // one as the block is how a graphics program with a storage buffer would have had its uniform
                    // block replaced by it - and how a compute program would have had no storage bindings at all.
                    existing.storageBlocks.add(block);
                    continue;
                }
                existing.blockSet = block.set();
                existing.blockBinding = block.binding();
                blockSize = Math.max(blockSize, block.size());
                for (SpirvReflection.Member member : block.members()) {
                    Uniform uniform = new Uniform(location++, member.name(), false, member.offset(),
                            member.size(), member.arrayStride(), block.set(), block.binding());
                    existing.uniforms.add(uniform);
                    existing.uniformsByName.put(uniform.name(), uniform);
                }
            }
        }
        existing.blockBytes = new byte[blockSize];

        // One entry per (set, binding), because that is what a descriptor set layout is: a binding, not a name. Both
        // stages may declare the same sampler - a shader that samples in the vertex stage as well - and the two
        // reflections describe the same binding. Keeping both would make a layout with two bindings at one index.
        Long2ObjectMap<Uniform> samplers = new Long2ObjectLinkedOpenHashMap<>();
        for (Uniform uniform : existing.uniforms) {
            if (!uniform.sampler()) {
                continue;
            }
            long key = ((long) uniform.descriptorSet() << 32) | (uniform.binding() & 0xFFFFFFFFL);
            Uniform previous = samplers.putIfAbsent(key, uniform);
            if (previous != null && !previous.name().equals(uniform.name())) {
                LOGGER.warn("program {}: {} and {} are both at set {} binding {}, so only {} can be bound",
                        program, previous.name(), uniform.name(), uniform.descriptorSet(), uniform.binding(),
                        previous.name());
            }
        }
        List<Uniform> ordered = new ArrayList<>(samplers.values());
        ordered.sort(java.util.Comparator.<Uniform>comparingInt(Uniform::descriptorSet)
                .thenComparingInt(Uniform::binding));
        existing.samplerUniforms = List.copyOf(ordered);

        byte[] vertexModule = existing.stageModule(VERTEX_SHADER);
        if (vertexModule == null) {
            existing.vertexInputLocations = new int[0];
        } else {
            IntOpenHashSet locations = new IntOpenHashSet();
            for (SpirvReflection.StageVariable variable : SpirvReflection.stageInterface(vertexModule)) {
                if (!variable.output()) {
                    locations.add(variable.location());
                }
            }
            // Sorted, because the pipeline's vertex input descriptions are built in this order. A set first, then a
            // sort: two stages may declare the same location and a pipeline must not describe it twice.
            int[] sorted = locations.toIntArray();
            IntArrays.quickSort(sorted);
            existing.vertexInputLocations = sorted;
        }
        existing.linked = true;
    }

    /**
     * A fragment-only program may read the fixed-function varyings, but it may not invent its own.
     *
     * <p>The stand-in writes only {@code outlandsTexCoord[]} and {@code outlandsFfpColor}. Without this check a failed
     * vertex stage was silently replaced by the stand-in and the program linked even though its fragment stage read
     * {@code worldPos}, {@code center} or another varying nothing wrote. SPIR-V leaves those inputs undefined, so the
     * draw ran with garbage instead of falling back. Twilight Forest exposed this when seven vertex stages failed to
     * compile: six programs reported LINK_STATUS=1 and only the one whose fragment stage also failed fell back.</p>
     */
    private static void validateSyntheticVertexInterface(Program program, StringBuilder problems) {
        byte[] fragment = program.stageModule(FRAGMENT_SHADER);
        if (fragment == null) {
            return;
        }
        List<SpirvReflection.StageVariable> outputs = SpirvReflection.stageInterface(program.syntheticVertex).stream()
                .filter(SpirvReflection.StageVariable::output)
                .toList();
        for (SpirvReflection.StageVariable input : SpirvReflection.stageInterface(fragment)) {
            if (input.output()) {
                continue;
            }
            boolean matched = outputs.stream().anyMatch(output -> output.location() == input.location()
                    && output.name().equals(input.name()));
            if (!matched) {
                problems.append("fragment input ").append(input.name()).append(" at location ")
                        .append(input.location()).append(" has no matching fixed-function vertex output\n");
            }
        }
    }

    /**
     * {@code glGetProgrami}: {@link #LINK_STATUS}, {@link #VALIDATE_STATUS} and {@link #INFO_LOG_LENGTH}.
     *
     * <p><b>Validation answers the link status, and that is the truthful answer here.</b> GL's validation asks whether
     * the program can run <i>under the current state</i> - too many uniforms, a sampler of a disabled type, and so on.
     * This backend has no such state to fail against: a pipeline is built per draw from the program plus that draw's
     * state, so an impossible combination fails when it is created and names itself. Answering 0 instead, which is
     * what happened before, made seven shader loaders report "validation failed" for a program that then drew fine.</p>
     */
    public static int programStatus(int program, int parameter) {
        Program existing = PROGRAMS.get(program);
        if (existing == null) {
            return 0;
        }
        return switch (parameter) {
            case LINK_STATUS, VALIDATE_STATUS -> existing.linked() ? 1 : 0;
            case INFO_LOG_LENGTH -> logLength(existing.log());
            default -> 0;
        };
    }

    /**
     * {@code glValidateProgramARB}: nothing to do, because there is no fixed state for a program to be invalid under.
     *
     * <p>Recorded rather than ignored so the report names the program if a later implementation ever has something to
     * check; the status it would set is already what {@link #programStatus} answers.</p>
     */
    public static void validateProgram(int program) {
        if (!PROGRAMS.containsKey(program)) {
            LOGGER.warn("glValidateProgramARB({}): no such program", program);
        }
    }

    public static String programLog(int program) {
        Program existing = PROGRAMS.get(program);
        return existing == null ? "" : existing.log();
    }

    public static void deleteProgram(int program) {
        PROGRAMS.remove(program);
        if (currentProgram == program) {
            currentProgram = 0;
        }
    }

    /** {@code glUseProgram}. Recorded; the backend draws with it. */
    public static void useProgram(int program) {
        currentProgram = program == 0 || PROGRAMS.containsKey(program) ? program : 0;
    }

    public static int currentProgram() {
        return currentProgram;
    }

    /** The program a handle refers to, for the backend. Null when it does not exist or is unlinked. */
    public static Program program(int program) {
        Program existing = PROGRAMS.get(program);
        return existing != null && existing.linked ? existing : null;
    }

    /**
     * {@code glGetUniformLocation}: -1 when the program has no such name, exactly as GL does - the game checks for
     * that and skips the uniform.
     */
    public static int uniformLocation(int program, CharSequence name) {
        Program existing = PROGRAMS.get(program);
        if (existing == null || name == null) {
            return -1;
        }
        Uniform uniform = existing.uniformsByName.get(name.toString());
        return uniform == null ? -1 : uniform.location();
    }

    // region uniform writes -----------------------------------------------------

    /** {@code glUniform1i}: for a sampler this is the texture unit index; for anything else, four bytes. */
    public static void uniform1i(int location, int value) {
        Uniform uniform = uniformAt(location);
        if (uniform != null && uniform.sampler()) {
            // A sampler has no place in the block: the value names a texture unit, and the backend resolves it when
            // it binds descriptors. Writing it into the block would overwrite whichever member sits at offset 0.
            Program program = programOf(location);
            if (program != null) {
                program.setSamplerUnit(uniform.name(), value);
            }
            return;
        }
        writeInt(location, 0, value);
    }

    public static void uniform1f(int location, float value) {
        writeFloat(location, 0, value);
    }

    public static void uniform2f(int location, float x, float y) {
        writeFloat(location, 0, x);
        writeFloat(location, 4, y);
    }

    public static void uniform3f(int location, float x, float y, float z) {
        writeFloat(location, 0, x);
        writeFloat(location, 4, y);
        writeFloat(location, 8, z);
    }

    public static void uniform4f(int location, float x, float y, float z, float w) {
        writeFloat(location, 0, x);
        writeFloat(location, 4, y);
        writeFloat(location, 8, z);
        writeFloat(location, 12, w);
    }

    public static void uniform1(int location, FloatBuffer values) {
        writeFloats(location, values, 1);
    }

    /** {@code glUniform1iv}: integer vectors, used by the game for its ivec uniforms. */
    public static void uniform1i(int location, IntBuffer values) {
        writeInts(location, values, 1);
    }

    /**
     * {@code glUniform2i}: two integers.
     *
     * <p>The scalar spelling of an integer vector, which is what the ARB form and the core form both use when the
     * components are known at the call site. It writes the same block the {@link IntBuffer} form writes, component for
     * component: a {@code bool} or an {@code int} uniform is four bytes at the uniform's own offset.</p>
     */
    public static void uniform2i(int location, int v0, int v1) {
        writeInt(location, 0, v0);
        writeInt(location, 4, v1);
    }

    /** {@code glUniform3i}: three integers. */
    public static void uniform3i(int location, int v0, int v1, int v2) {
        writeInt(location, 0, v0);
        writeInt(location, 4, v1);
        writeInt(location, 8, v2);
    }

    /** {@code glUniform4i}: four integers. */
    public static void uniform4i(int location, int v0, int v1, int v2, int v3) {
        writeInt(location, 0, v0);
        writeInt(location, 4, v1);
        writeInt(location, 8, v2);
        writeInt(location, 12, v3);
    }

    public static void uniform2i(int location, IntBuffer values) {
        writeInts(location, values, 2);
    }

    public static void uniform3i(int location, IntBuffer values) {
        writeInts(location, values, 3);
    }

    public static void uniform4i(int location, IntBuffer values) {
        writeInts(location, values, 4);
    }

    public static void uniform2(int location, FloatBuffer values) {
        writeFloats(location, values, 2);
    }

    public static void uniform3(int location, FloatBuffer values) {
        writeFloats(location, values, 3);
    }

    public static void uniform4(int location, FloatBuffer values) {
        writeFloats(location, values, 4);
    }

    /** {@code glUniformMatrix4}: column-major, and GL's transpose flag is honoured rather than ignored. */
    public static void uniformMatrix4(int location, boolean transpose, FloatBuffer matrices) {
        Uniform uniform = uniformAt(location);
        if (uniform == null || matrices == null) {
            return;
        }
        FloatBuffer view = matrices.duplicate();
        view.rewind();
        if (view.remaining() < 16) {
            return;
        }
        Program program = currentProgramOf(location);
        ByteBuffer target = ByteBuffer.wrap(program.blockBytes()).order(java.nio.ByteOrder.nativeOrder());
        // One matrix is 64 bytes in std140 and array elements follow each other at that same distance, so a buffer of
        // several matrices is written whole rather than only its first.
        int elements = Math.min(view.remaining() / 16, uniform.size() / 64);
        float[] values = new float[16];
        for (int element = 0; element < elements; element++) {
            view.get(values);
            float[] written = transpose ? transpose4(values) : values;
            int base = uniform.offset() + element * 64;
            for (int i = 0; i < 16 && base + i * 4 + 4 <= target.capacity(); i++) {
                target.putFloat(base + i * 4, written[i]);
            }
        }
    }

    private static float[] transpose4(float[] m) {
        float[] out = new float[16];
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                out[column * 4 + row] = m[row * 4 + column];
            }
        }
        return out;
    }

    /** {@code glUniformMatrix2fv}: four floats, column-major. */
    public static void uniformMatrix2(int location, boolean transpose, FloatBuffer matrices) {
        writeMatrix(location, transpose, matrices, 2);
    }

    /** {@code glUniformMatrix3fv}: nine floats, column-major. */
    public static void uniformMatrix3(int location, boolean transpose, FloatBuffer matrices) {
        writeMatrix(location, transpose, matrices, 3);
    }

    private static void writeMatrix(int location, boolean transpose, FloatBuffer matrices, int order) {
        Uniform uniform = uniformAt(location);
        if (uniform == null || matrices == null) {
            return;
        }
        Program program = programOf(location);
        if (program == null) {
            return;
        }
        int components = order * order;
        // Within one matrix the columns are written as they arrive, which is what a mat4's std140 layout amounts to
        // anyway (four 16-byte columns, no gaps). Between the matrices of an array the member's own stride applies.
        int elementBytes = uniform.arrayStride() > 0 ? uniform.arrayStride() : components * Float.BYTES;
        FloatBuffer view = matrices.duplicate();
        view.rewind();
        if (view.remaining() < components) {
            return;
        }
        ByteBuffer target = ByteBuffer.wrap(program.blockBytes()).order(java.nio.ByteOrder.nativeOrder());
        int elements = Math.min(view.remaining() / components, uniform.size() / elementBytes);
        float[] values = new float[components];
        for (int element = 0; element < elements; element++) {
            view.get(values);
            float[] written = values;
            if (transpose) {
                written = new float[components];
                for (int row = 0; row < order; row++) {
                    for (int column = 0; column < order; column++) {
                        written[column * order + row] = values[row * order + column];
                    }
                }
            }
            int base = uniform.offset() + element * elementBytes;
            for (int i = 0; i < components && base + i * 4 + 4 <= target.capacity(); i++) {
                target.putFloat(base + i * 4, written[i]);
            }
        }
    }

    private static void writeInt(int location, int offset, int value) {
        Uniform uniform = uniformAt(location);
        if (uniform == null) {
            return;
        }
        Program program = programOf(location);
        if (program == null || uniform.offset() + offset + 4 > program.blockBytes().length) {
            return;
        }
        ByteBuffer.wrap(program.blockBytes()).order(java.nio.ByteOrder.nativeOrder())
                .putInt(uniform.offset() + offset, value);
    }

    private static void writeFloat(int location, int offset, float value) {
        Uniform uniform = uniformAt(location);
        if (uniform == null) {
            return;
        }
        Program program = programOf(location);
        if (program == null || uniform.offset() + offset + 4 > program.blockBytes().length) {
            return;
        }
        ByteBuffer.wrap(program.blockBytes()).order(java.nio.ByteOrder.nativeOrder())
                .putFloat(uniform.offset() + offset, value);
    }

    private static void writeFloats(int location, FloatBuffer values, int components) {
        Uniform uniform = uniformAt(location);
        if (uniform == null || values == null) {
            return;
        }
        Program program = programOf(location);
        if (program == null) {
            return;
        }
        FloatBuffer view = values.duplicate();
        view.rewind();
        int packedElement = components * Float.BYTES;
        int stride = uniform.arrayStride() > 0 ? uniform.arrayStride() : packedElement;
        int elements = Math.min(view.remaining() / components, uniform.size() / stride);
        if (elements <= 0) {
            return;
        }
        ByteBuffer target = ByteBuffer.wrap(program.blockBytes()).order(java.nio.ByteOrder.nativeOrder());
        for (int element = 0; element < elements; element++) {
            int base = uniform.offset() + element * stride;
            for (int component = 0; component < components; component++) {
                int at = base + component * Float.BYTES;
                if (at + Float.BYTES > target.capacity()) {
                    return;
                }
                target.putFloat(at, view.get(element * components + component));
            }
        }
    }

    /** std140's array stride: every element of an array of scalars or vectors occupies this many bytes. */
    private static final int STD140_ARRAY_STRIDE = 16;

    private static void writeInts(int location, IntBuffer values, int components) {
        Uniform uniform = uniformAt(location);
        if (uniform == null || values == null) {
            return;
        }
        Program program = programOf(location);
        if (program == null) {
            return;
        }
        IntBuffer view = values.duplicate();
        view.rewind();
        int packedElement = components * Integer.BYTES;
        int stride = uniform.arrayStride() > 0 ? uniform.arrayStride() : packedElement;
        int elements = Math.min(view.remaining() / components, uniform.size() / stride);
        if (elements <= 0) {
            return;
        }
        ByteBuffer target = ByteBuffer.wrap(program.blockBytes()).order(java.nio.ByteOrder.nativeOrder());
        for (int element = 0; element < elements; element++) {
            int base = uniform.offset() + element * stride;
            for (int component = 0; component < components; component++) {
                int at = base + component * Integer.BYTES;
                if (at + Integer.BYTES > target.capacity()) {
                    return;
                }
                target.putInt(at, view.get(element * components + component));
            }
        }
    }


    /**
     * The program a uniform location belongs to, asked of the bound program first.
     *
     * <p><b>Why the bound program decides.</b> GL's uniform locations are the program's, not the renderer's, and are
     * only meaningful while that program is bound. The locations themselves are small integers handed out from 1 for
     * every program, so scanning every program in turn gave the write to whichever one happened to come first in the
     * map - a shader group's {@code ProjMat} was written into the main menu's program instead. Measured: the entity
     * outline's uniform block was all zeros, so its vertex stage produced a degenerate quad, every pass of the chain
     * drew nothing, and nothing about the result said why - no validation error, no warning, just an empty picture.</p>
     *
     * <p>The scan behind it is for the one case the game does on purpose: writing a uniform before binding the
     * program, which the self-tests do to set a value up front.</p>
     */
    private static Program programOf(int location) {
        Program bound = PROGRAMS.get(currentProgram);
        if (bound != null) {
            for (Uniform uniform : bound.uniforms) {
                if (uniform.location() == location) {
                    return bound;
                }
            }
        }
        for (Program program : PROGRAMS.values()) {
            if (program == bound) {
                continue;
            }
            for (Uniform uniform : program.uniforms) {
                if (uniform.location() == location) {
                    return program;
                }
            }
        }
        return null;
    }

    private static Program currentProgramOf(int location) {
        return programOf(location);
    }

    private static Uniform uniformAt(int location) {
        Program program = programOf(location);
        if (program == null) {
            return null;
        }
        for (Uniform uniform : program.uniforms) {
            if (uniform.location() == location) {
                return uniform;
            }
        }
        return null;
    }

    // endregion

    /**
     * {@code glGetAttribLocation}: the location an attribute was given.
     *
     * <p>Two sources, in the order GL itself uses them: a location the program asked for with
     * {@code glBindAttribLocation}, and otherwise the one the module's vertex stage actually declares. -1 when neither
     * has it, which is what GL returns for an attribute the shader does not read.</p>
     */
    public static int attribLocation(int program, CharSequence name) {
        Program existing = PROGRAMS.get(program);
        if (existing == null || name == null) {
            return -1;
        }
        Integer bound = existing.attributeLocations.get(name.toString());
        if (bound != null) {
            return bound;
        }
        byte[] vertex = existing.stageModule(VERTEX_SHADER);
        if (vertex == null) {
            return -1;
        }
        for (SpirvReflection.StageVariable variable : SpirvReflection.stageInterface(vertex)) {
            if (!variable.output() && variable.name().equals(name.toString())) {
                return variable.location();
            }
        }
        return -1;
    }

    /**
     * The vertex stage GL's fixed-function pipeline would have run, for a program that has none.
     *
     * <p>It declares the four canonical attributes, the same push-constant matrix the stream shader uses, and writes
     * the varyings a GL-era fragment stage reads - {@code gl_TexCoord[0..1]} and {@code gl_Color}, under the names
     * {@link net.minecraftforge.client.render.vulkan.shader.GlslPreprocessor} gives them. A fragment stage that
     * declares its own varyings instead would not link against this, which is correct: such a program needs its own
     * vertex stage, and on GL it would have needed one too.</p>
     */
    private static final String FIXED_FUNCTION_VERTEX = """
            #version 450
            layout(location = 0) in vec4 outlandsVertex;
            layout(location = 1) in vec4 outlandsVertexColor;
            layout(location = 2) in vec2 outlandsUv;
            layout(location = 3) in vec2 outlandsLightmap;
            layout(push_constant) uniform OutlandsFfpMatrices { mat4 outlandsMvp; };
            out vec4 outlandsTexCoord[2];
            out vec4 outlandsFfpColor;
            void main() {
                gl_Position = outlandsMvp * outlandsVertex;
                outlandsTexCoord[0] = vec4(outlandsUv, 0.0, 1.0);
                // 65535: the lightmap attribute is a 16-bit unorm holding a 0..240 coordinate, and gl_TexCoord[1] in
                // GL is the raw number - a shader samples it with the sampler's wrap mode doing the clamping.
                outlandsTexCoord[1] = vec4(outlandsLightmap * 65535.0, 0.0, 1.0);
                outlandsFfpColor = outlandsVertexColor;
            }
            """;

    private static volatile byte[] fixedFunctionVertexModule;
    private static volatile boolean fixedFunctionVertexFailed;

    /** The fixed-function vertex module, compiled once, or {@code null} when it cannot be built here. */
    private static byte[] fixedFunctionVertex() {
        byte[] module = fixedFunctionVertexModule;
        if (module != null || fixedFunctionVertexFailed) {
            return module;
        }
        try {
            module = net.minecraftforge.client.render.vulkan.shader.GlslCompiler.compile(
                    FIXED_FUNCTION_VERTEX, net.minecraftforge.client.render.vulkan.shader.GlslCompiler.Stage.VERTEX,
                    "fixed-function vertex stage");
            fixedFunctionVertexModule = module;
            return module;
        } catch (RuntimeException e) {
            fixedFunctionVertexFailed = true;
            LOGGER.warn("the fixed-function vertex stage did not compile; a fragment-only program cannot be linked",
                    e);
            return null;
        }
    }

    /** Test and backend support: drops everything, as a context loss would. */
    public static void reset() {
        SHADERS.clear();
        PROGRAMS.clear();
        currentProgram = 0;
    }
}
