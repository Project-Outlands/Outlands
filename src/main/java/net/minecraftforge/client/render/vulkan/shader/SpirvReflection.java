package net.minecraftforge.client.render.vulkan.shader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a SPIR-V module declares, in the terms a GL implementation has to answer in.
 *
 * <p><b>Why this is needed at all.</b> GL binds attributes and uniforms by name: {@code glGetUniformLocation(program,
 * "DiffuseSampler")} is how the game's {@code ShaderManager} finds anything. SPIR-V has no names. So the names, and
 * the locations and bindings the compiler assigned to them, have to be read back out of the module - that is this
 * class. Everything else about the shader path depends on it, which is why it exists before any of the rest.</p>
 *
 * <p><b>What is read.</b> The uniform variables and their decorations ({@code DescriptorSet}, {@code Binding}), the
 * uniform blocks' members with their offsets, and the declared size of each member's type. That is the minimum both
 * ends need: the descriptor set layout when the pipeline is built, and the byte layout when the game hands over a
 * {@code glUniform4f}.</p>
 *
 * <p><b>Why the id tables here are boxed.</b> Everything below keys on SPIR-V ids, and those tables are built once per
 * link - a few thousand entries for a large module, and only when a module is linked, against per-draw and per-frame
 * paths elsewhere that are all primitive-keyed ({@code GlShaders}, {@code VulkanPrograms}, {@code VulkanTextures}).
 * Spending {@code Int2ObjectOpenHashMap} on them would buy a one-off allocation against a binary parser whose tables
 * read as "id to name"; the trade was made deliberately, not missed.</p>
 */
public final class SpirvReflection {

    private static final int MAGIC = 0x07230203;

    // Instruction opcodes, from the SPIR-V specification.
    private static final int OP_NAME = 5;
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_MEMBER_NAME = 6;
    private static final int OP_TYPE_BOOL = 20;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_TYPE_IMAGE = 25;
    private static final int OP_TYPE_SAMPLER = 26;
    private static final int OP_TYPE_SAMPLED_IMAGE = 27;
    private static final int OP_TYPE_ARRAY = 28;
    private static final int OP_TYPE_RUNTIME_ARRAY = 29;
    private static final int OP_TYPE_STRUCT = 30;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_CONSTANT = 43;
    private static final int OP_VARIABLE = 59;
    private static final int OP_DECORATE = 71;
    private static final int OP_MEMBER_DECORATE = 72;

    // Decorations.
    private static final int DECORATION_BLOCK = 2;
    private static final int DECORATION_BINDING = 33;
    private static final int DECORATION_DESCRIPTOR_SET = 34;
    private static final int DECORATION_OFFSET = 35;
    private static final int DECORATION_ARRAY_STRIDE = 6;
    /** {@code StorageBuffer}: a shader storage block, which is how the per-draw data reaches the stream shader. */
    private static final int STORAGE_STORAGE_BUFFER = 12;
    private static final int DECORATION_LOCATION = 30;

    // Storage classes.
    private static final int STORAGE_UNIFORM_CONSTANT = 0;
    private static final int STORAGE_INPUT = 1;
    private static final int STORAGE_UNIFORM = 2;
    private static final int STORAGE_OUTPUT = 3;
    /** {@code PushConstant}: the block that is not a descriptor, so it has no set or binding. */
    private static final int STORAGE_PUSH_CONSTANT = 9;

    /** Execution models, from the SPIR-V specification: the stage a module is written for. */
    public static final int EXECUTION_VERTEX = 0;
    public static final int EXECUTION_FRAGMENT = 4;

    /** One sampled texture the shader reads. */
    public record Sampler(String name, int set, int binding) {}

    /**
     * One stage input or output, with the location it was given.
     *
     * <p>This is the interface between two stages, and the reason it is read back rather than assumed: GL links a
     * {@code varying} by <i>name</i>, and SPIR-V links by <i>location</i>. Two modules compiled separately can agree
     * on the name and disagree on the location, and the result is a shader that runs, draws, and reads garbage - which
     * is the failure mode with no exception attached.</p>
     */
    public record StageVariable(String name, int location, boolean output) {}

    /** One member of a uniform block, as the compiler laid it out. */
    /** @param arrayStride the element stride when this member is an array, 0 otherwise */
    public record Member(String name, int offset, int size, int arrayStride) {}

    /** One uniform block: what GL calls one of a shader's uniforms. */
    /**
     * @param arrayStride when the block is a single array of a struct - a storage buffer of per-draw blocks - the
     *                    stride between entries and the members of one entry, rather than of the wrapper
     */
    /**
     * @param storage whether this is a shader storage block rather than a uniform block. The two are the same thing to
     *                GLSL and different descriptor types to Vulkan, and a compute program's data is all the former
     */
    public record Block(String name, int set, int binding, List<Member> members, int size, int arrayStride,
                        boolean storage, String blockName) {
        /** The offset of a member, or -1 when the block has no such member. */
        public int offsetOf(String memberName) {
            for (Member member : members) {
                if (member.name().equals(memberName)) {
                    return member.offset();
                }
            }
            return -1;
        }
    }

    /** What a module declares. */
    public record Module(List<Sampler> samplers, List<Block> blocks, List<Block> pushConstants) {
        public Sampler sampler(String samplerName) {
            for (Sampler sampler : samplers) {
                if (sampler.name().equals(samplerName)) {
                    return sampler;
                }
            }
            return null;
        }

        public Block block(String blockName) {
            for (Block block : blocks) {
                if (block.name().equals(blockName)) {
                    return block;
                }
            }
            return null;
        }

        /** The block a named uniform lives in, or null. GL names the member, not the block, so this is the lookup. */
        public Block blockContaining(String memberName) {
            for (Block block : blocks) {
                if (block.offsetOf(memberName) >= 0) {
                    return block;
                }
            }
            return null;
        }
    }

    private SpirvReflection() {}

    /**
     * The stage a module declares, from its {@code OpEntryPoint}.
     *
     * <p>Used to reject a module that was shipped next to a shader of the other stage: a vertex shader fed a fragment
     * module compiles, links and then draws nothing, which is far harder to diagnose than refusing it here.</p>
     *
     * @return the execution model, or -1 when the module has no entry point
     */
    public static int executionModel(byte[] spirv) {
        int[] words = toWords(spirv);
        if (words.length < 5 || words[0] != MAGIC) {
            return -1;
        }
        int index = 5;
        while (index < words.length) {
            int head = words[index];
            int opcode = head & 0xFFFF;
            int count = head >>> 16;
            if (count == 0 || index + count > words.length) {
                break;
            }
            if (opcode == OP_ENTRY_POINT && count >= 3) {
                return words[index + 1];
            }
            index += count;
        }
        return -1;
    }

    /**
     * The stage inputs and outputs a module declares, in declaration order.
     *
     * <p>Only variables with a {@code Location} decoration are reported: without one the interface is not fixed at
     * compile time, and a module like that is exactly what this method exists to catch.</p>
     */
    public static List<StageVariable> stageInterface(byte[] spirv) {
        int[] words = toWords(spirv);
        if (words.length < 5 || words[0] != MAGIC) {
            throw new IllegalArgumentException("not a SPIR-V module: " + spirv.length + " bytes");
        }
        Map<Integer, String> names = new LinkedHashMap<>();
        Map<Integer, Integer> locations = new LinkedHashMap<>();
        Map<Integer, int[]> pointers = new LinkedHashMap<>();
        List<int[]> variables = new ArrayList<>();
        List<StageVariable> result = new ArrayList<>();

        int index = 5;
        while (index < words.length) {
            int head = words[index];
            int opcode = head & 0xFFFF;
            int count = head >>> 16;
            if (count == 0 || index + count > words.length) {
                break;
            }
            switch (opcode) {
                case OP_NAME -> names.put(words[index + 1], string(words, index + 2, count - 2));
                case OP_TYPE_POINTER -> pointers.put(words[index + 1], new int[] {words[index + 3], words[index + 2]});
                case OP_DECORATE -> {
                    if (words[index + 2] == DECORATION_LOCATION && count > 3) {
                        locations.put(words[index + 1], words[index + 3]);
                    }
                }
                case OP_VARIABLE -> variables.add(new int[] {words[index + 1], words[index + 2]});
                default -> {
                }
            }
            index += count;
        }

        for (int[] variable : variables) {
            int[] pointer = pointers.get(variable[0]);
            if (pointer == null) {
                continue;
            }
            int storage = pointer[1];
            if (storage != STORAGE_INPUT && storage != STORAGE_OUTPUT) {
                continue;
            }
            Integer location = locations.get(variable[1]);
            if (location == null) {
                continue;
            }
            result.add(new StageVariable(nameOf(names, variable[1], "location" + location), location,
                    storage == STORAGE_OUTPUT));
        }
        return result;
    }

    /**
     * Reads a module's interface.
     *
     * @throws IllegalArgumentException when the bytes are not a SPIR-V module, which is a caller bug rather than a
     *                                  shader problem
     */
    public static Module reflect(byte[] spirv) {
        int[] words = toWords(spirv);
        if (words.length < 5 || words[0] != MAGIC) {
            throw new IllegalArgumentException("not a SPIR-V module: " + spirv.length + " bytes");
        }

        TypeTable types = new TypeTable();
        Map<Integer, String> names = new LinkedHashMap<>();
        Map<Integer, int[]> decorations = new LinkedHashMap<>();
        Map<Integer, Map<Integer, Integer>> memberOffsets = new LinkedHashMap<>();
        Map<Integer, String> memberNames = new LinkedHashMap<>();
        Map<Integer, long[]> constants = new LinkedHashMap<>();
        List<int[]> variables = new ArrayList<>();

        int index = 5;
        while (index < words.length) {
            int head = words[index];
            int opcode = head & 0xFFFF;
            int count = head >>> 16;
            if (count == 0 || index + count > words.length) {
                // A truncated instruction means the module is malformed; stop rather than read past the end.
                break;
            }
            switch (opcode) {
                case OP_NAME -> names.put(words[index + 1], string(words, index + 2, count - 2));
                case OP_MEMBER_NAME -> memberNames.put(
                        (words[index + 1] << 8) | words[index + 2], string(words, index + 3, count - 3));
                case OP_TYPE_BOOL -> types.add(words[index + 1], new Type(TypeKind.BOOL, 4, 0));
                case OP_TYPE_INT, OP_TYPE_FLOAT -> types.add(words[index + 1],
                        new Type(opcode == OP_TYPE_INT ? TypeKind.INT : TypeKind.FLOAT,
                                words[index + 2] / 8, 0));
                case OP_TYPE_VECTOR -> types.add(words[index + 1],
                        new Type(TypeKind.VECTOR, 0, words[index + 2], words[index + 3]));
                case OP_TYPE_MATRIX -> types.add(words[index + 1],
                        new Type(TypeKind.MATRIX, 0, words[index + 2], words[index + 3]));
                case OP_TYPE_IMAGE -> types.add(words[index + 1], new Type(TypeKind.IMAGE, 0, 0));
                case OP_TYPE_SAMPLER -> types.add(words[index + 1], new Type(TypeKind.SAMPLER, 0, 0));
                case OP_TYPE_SAMPLED_IMAGE -> types.add(words[index + 1],
                        new Type(TypeKind.SAMPLED_IMAGE, 0, words[index + 2], 0));
                case OP_TYPE_ARRAY -> types.add(words[index + 1],
                        new Type(TypeKind.ARRAY, 0, words[index + 2], words[index + 3]));
                case OP_TYPE_RUNTIME_ARRAY -> types.add(words[index + 1],
                        new Type(TypeKind.ARRAY, 0, words[index + 2], 0));
                case OP_TYPE_STRUCT -> {
                    int[] members = new int[count - 2];
                    System.arraycopy(words, index + 2, members, 0, members.length);
                    types.add(words[index + 1], new Type(TypeKind.STRUCT, 0, members));
                }
                // A pointer carries both the storage class (which decides sampler vs block) and the pointee type.
                case OP_TYPE_POINTER -> types.add(words[index + 1],
                        new Type(TypeKind.POINTER, 0, words[index + 3], words[index + 2]));
                case OP_CONSTANT -> constants.put(words[index + 2], new long[] {words[index + 3] & 0xFFFFFFFFL});
                case OP_VARIABLE -> variables.add(new int[] {words[index + 1], words[index + 2]});
                case OP_DECORATE -> {
                    int target = words[index + 1];
                    int decoration = words[index + 2];
                    int value = count > 3 ? words[index + 3] : 1;
                    decorations.computeIfAbsent(target, k -> new int[64])[decoration] = value + 1;
                }
                case OP_MEMBER_DECORATE -> {
                    int key = (words[index + 1] << 8) | words[index + 2];
                    int decoration = words[index + 3];
                    int value = words[index + 4];
                    memberOffsets.computeIfAbsent(key, k -> new LinkedHashMap<>()).put(decoration, value);
                }
                default -> {
                }
            }
            index += count;
        }

        List<Sampler> samplers = new ArrayList<>();
        List<Block> blocks = new ArrayList<>();
        List<Block> pushConstants = new ArrayList<>();
        for (int[] variable : variables) {
            int pointerType = variable[0];
            int id = variable[1];
            Type pointer = types.get(pointerType);
            if (pointer == null || pointer.kind != TypeKind.POINTER) {
                continue;
            }
            int storage = pointer.arrayStrideOrMemberCount;   // the pointer's storage class, per Type's comment
            int pointee = pointer.memberOrComponent;
            // A sampler pairs an image with a sampler state; a buffer is a struct.
            Type resolved = types.resolve(pointee);
            int[] decor = decorations.getOrDefault(id, new int[64]);
            int set = Math.max(0, decor[DECORATION_DESCRIPTOR_SET] - 1);
            int binding = Math.max(0, decor[DECORATION_BINDING] - 1);

            if (storage == STORAGE_UNIFORM_CONSTANT) {
                samplers.add(new Sampler(nameOf(names, id, "sampler" + binding), set, binding));
            } else if ((storage == STORAGE_UNIFORM || storage == STORAGE_PUSH_CONSTANT
                    || storage == STORAGE_STORAGE_BUFFER)
                    && resolved != null && resolved.kind == TypeKind.STRUCT) {
                boolean isBlock = hasDecoration(decor, DECORATION_BLOCK);
                int arrayStride = 0;
                // A storage buffer of per-draw blocks is a struct whose only member is a runtime array of a struct.
                // What a caller wants to compare against the writer is one entry, not the wrapper around it - and the
                // stride, because the draw that reads entry N computes its address as N * stride.
                if (storage == STORAGE_STORAGE_BUFFER && resolved.memberTypes.length == 1) {
                    int arrayId = resolved.memberTypes[0];
                    Type array = types.resolve(arrayId);
                    if (array != null && array.kind == TypeKind.ARRAY) {
                        Type element = types.resolve(array.memberOrComponent);
                        if (element != null && element.kind == TypeKind.STRUCT) {
                            arrayStride = arrayStrideOf(arrayId, types, decorations);
                            resolved = element;
                        }
                    }
                }
                List<Member> members = new ArrayList<>();
                int blockSize = 0;
                for (int i = 0; i < resolved.memberTypes.length; i++) {
                    int memberId = resolved.memberTypes[i];
                    Map<Integer, Integer> offsets = memberOffsets.getOrDefault(
                            (resolved.declarationId << 8) | i, Map.of());
                    int offset = offsets.getOrDefault(DECORATION_OFFSET, 0);
                    int size = types.paddedSizeOf(memberId, constants, decorations);
                    members.add(new Member(memberNameOf(memberNames, resolved, i,
                            nameOf(names, memberId, "member" + i)), offset, size, arrayStrideOf(memberId, types, decorations)));
                    blockSize = Math.max(blockSize, offset + size);
                }
                if (isBlock || !members.isEmpty()) {
                    // Two names, because GLSL has two: `buffer Foo { uint x[]; } bar;` declares a block called Foo and
                    // an instance called bar, and a mod will name its buffer after whichever it wrote first. The
                    // instance name is what the shader's expressions use; the block name is the declaration's.
                    String blockName = nameOf(names, resolved.declarationId, "");
                    Block block = new Block(nameOf(names, id, "uniforms"), set, binding, members, blockSize,
                            arrayStride, storage == STORAGE_STORAGE_BUFFER, blockName);
                    // Kept apart from the descriptor blocks: a push constant has no set to bind, and a caller
                    // asking "what does this block cost" means the size Vulkan's 128-byte limit is spent on.
                    (storage == STORAGE_PUSH_CONSTANT ? pushConstants : blocks).add(block);
                }
            }
        }
        return new Module(List.copyOf(samplers), List.copyOf(blocks), List.copyOf(pushConstants));
    }

    /**
     * The element stride of an array type.
     *
     * <p>{@code ArrayStride} decorates the array <em>type</em>, not the member that uses it, so it is looked up by
     * type id. It is the number a shader-side index multiplies by, which makes it the one value a per-draw buffer
     * cannot get wrong.</p>
     */
    private static int arrayStrideOf(int typeId, TypeTable types, Map<Integer, int[]> decorations) {
        Type type = types.resolve(typeId);
        if (type == null || type.kind != TypeKind.ARRAY) {
            return 0;
        }
        int[] decor = decorations.getOrDefault(typeId, new int[64]);
        return Math.max(0, decor[DECORATION_ARRAY_STRIDE] - 1);
    }

    private static boolean hasDecoration(int[] decorations, int decoration) {
        return decoration < decorations.length && decorations[decoration] != 0;
    }

    private static String nameOf(Map<Integer, String> names, int id, String fallback) {
        String name = names.get(id);
        return name == null || name.isEmpty() ? fallback : name;
    }

    private static String memberNameOf(Map<Integer, String> memberNames, Type struct, int memberIndex,
                                       String fallback) {
        String name = memberNames.get((struct.declarationId << 8) | memberIndex);
        return name == null || name.isEmpty() ? fallback : name;
    }

    private static int[] toWords(byte[] bytes) {
        int[] words = new int[bytes.length / 4];
        for (int i = 0; i < words.length; i++) {
            int at = i * 4;
            words[i] = (bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8)
                    | ((bytes[at + 2] & 0xFF) << 16) | ((bytes[at + 3] & 0xFF) << 24);
        }
        return words;
    }

    /** A null-terminated UTF-8 string packed into consecutive words. */
    private static String string(int[] words, int from, int wordCount) {
        byte[] bytes = new byte[wordCount * 4];
        for (int i = 0; i < wordCount; i++) {
            int word = words[from + i];
            bytes[i * 4] = (byte) word;
            bytes[i * 4 + 1] = (byte) (word >>> 8);
            bytes[i * 4 + 2] = (byte) (word >>> 16);
            bytes[i * 4 + 3] = (byte) (word >>> 24);
        }
        int end = 0;
        while (end < bytes.length && bytes[end] != 0) {
            end++;
        }
        return new String(bytes, 0, end, java.nio.charset.StandardCharsets.UTF_8);
    }

    private enum TypeKind { BOOL, INT, FLOAT, VECTOR, MATRIX, IMAGE, SAMPLER, SAMPLED_IMAGE, ARRAY, STRUCT, POINTER }

    /**
     * One type declaration.
     *
     * <p>The field names are deliberately generic: a vector needs a component type and a count, an array an element
     * type and a length, a pointer a storage class and a pointee. Spelling them apart would mean a hierarchy for four
     * integers.</p>
     */
    private static final class Type {
        final TypeKind kind;
        final int scalarSize;
        final int memberOrComponent;
        final int arrayStrideOrMemberCount;
        final int[] memberTypes;
        int declarationId;

        Type(TypeKind kind, int scalarSize, int memberOrComponent) {
            this(kind, scalarSize, memberOrComponent, 0);
        }

        Type(TypeKind kind, int scalarSize, int memberOrComponent, int arrayStrideOrMemberCount) {
            this.kind = kind;
            this.scalarSize = scalarSize;
            this.memberOrComponent = memberOrComponent;
            this.arrayStrideOrMemberCount = arrayStrideOrMemberCount;
            this.memberTypes = null;
        }

        Type(TypeKind kind, int scalarSize, int[] memberTypes) {
            this.kind = kind;
            this.scalarSize = scalarSize;
            this.memberOrComponent = 0;
            this.arrayStrideOrMemberCount = 0;
            this.memberTypes = memberTypes;
        }
    }

    private static final class TypeTable {
        private final Map<Integer, Type> byId = new LinkedHashMap<>();

        void add(int id, Type type) {
            type.declarationId = id;
            byId.put(id, type);
        }

        Type get(int id) {
            return byId.get(id);
        }

        /** Walks through pointers and sampled-image wrappers to the type that describes the data. */
        Type resolve(int id) {
            Type type = byId.get(id);
            int guard = 0;
            while (type != null && guard++ < 8) {
                if (type.kind == TypeKind.POINTER) {
                    type = byId.get(type.memberOrComponent);
                } else if (type.kind == TypeKind.SAMPLED_IMAGE) {
                    type = byId.get(type.memberOrComponent);
                } else {
                    return type;
                }
            }
            return type;
        }

        /** The declared size of a type as a block member, in bytes. Offsets come from the module, so no padding. */
        /**
         * The bytes a member occupies in its block, including std140's padding.
         *
         * <p><b>Why this is not just the sum of the components.</b> std140 rounds every array element up to 16 bytes and
         * every matrix column to 16, so {@code vec3 lights[4]} occupies 64 bytes rather than the 48 its floats measure
         * and {@code mat3} occupies 48 rather than 36. Using the packed figure for a block's extent truncates the
         * buffer a program is given: the elements past the first had nowhere to be written, which is how an array of
         * lights ended up lit only at index 0 even after the writer knew about the stride.</p>
         */
        int paddedSizeOf(int id, Map<Integer, long[]> constants, Map<Integer, int[]> decorations) {
            Type type = resolve(id);
            if (type == null) {
                return 0;
            }
            return switch (type.kind) {
                case ARRAY -> {
                    long[] length = constants.get(type.arrayStrideOrMemberCount);
                    long count = length == null ? 0 : length[0];
                    int element = Math.max(1, sizeOf(type.memberOrComponent, constants));
                    int stride = Math.max(element, arrayStrideOf(id, this, decorations));
                    yield (int) (stride * count);
                }
                case MATRIX -> {
                    int column = Math.max(1, sizeOf(type.memberOrComponent, constants));
                    yield roundTo16(column) * type.arrayStrideOrMemberCount;
                }
                default -> sizeOf(id, constants);
            };
        }

        private static int roundTo16(int bytes) {
            return (bytes + 15) & ~15;
        }

        int sizeOf(int id, Map<Integer, long[]> constants) {
            Type type = byId.get(id);
            if (type == null) {
                return 0;
            }
            return switch (type.kind) {
                case BOOL, INT, FLOAT -> type.scalarSize;
                case VECTOR, MATRIX -> sizeOf(type.memberOrComponent, constants) * type.arrayStrideOrMemberCount;
                case ARRAY -> {
                    long[] length = constants.get(type.arrayStrideOrMemberCount);
                    long count = length == null ? 0 : length[0];
                    yield (int) (sizeOf(type.memberOrComponent, constants) * count);
                }
                case STRUCT -> {
                    int size = 0;
                    if (type.memberTypes != null) {
                        for (int member : type.memberTypes) {
                            size += sizeOf(member, constants);
                        }
                    }
                    yield size;
                }
                default -> 0;
            };
        }
    }
}
