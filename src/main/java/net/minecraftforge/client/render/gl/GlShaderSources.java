package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.UnsupportedCapability;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The small GLSL compatibility surface accepted by the GL backend.
 *
 * <p><b>The portable contract is the stage shape and the attribute/uniform names, not a particular GLSL version.</b>
 * The GL backend therefore accepts the modern spellings used by the other backend ({@code in}, {@code out},
 * {@code texture}) and lowers them to GLSL 1.20, the highest version every GL 2.1 compatibility context is required to
 * provide. Constructs whose semantics cannot be preserved by that lowering are refused by name instead of being
 * compiled into a different effect. API vertex shaders are wrapped to convert Vulkan clip space to GL's; the
 * wrapper's {@code uOutlandsApiFlipY} uniform is set per draw by the backend.</p>
 *
 * <p><b>Fixed-pipeline input is one of those constructs.</b> A shader that reads {@code gl_ModelViewProjectionMatrix},
 * {@code gl_Vertex} or {@code gl_MultiTexCoord0} compiles under GLSL 1.20 and draws with whatever matrices and
 * attribute pointers the surrounding frame happened to leave current - which is not what the mod meant, and is not
 * something the backend can make right. Such a program is refused here, by name, and the message says what to send
 * instead.</p>
 */
final class GlShaderSources {

    static final String API_FLIP_Y_UNIFORM = "uOutlandsApiFlipY";

    /** The entry point the wrapper renames the mod's {@code main} to; reserved, like the uniform above. */
    static final String API_MAIN = "outlandsApiMain";

    private static final Pattern VERSION = Pattern.compile("(?m)^\\s*#version[^\\r\\n]*(?:\\r?\\n|$)");
    private static final Pattern FRAGMENT_OUT =
            Pattern.compile("(?m)^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?out\\s+vec4\\s+(\\w+)\\s*;\\s*(?:\\r?\\n|$)");
    private static final Pattern TEXTURE_CALL = Pattern.compile("\\btexture\\s*\\(");
    private static final Pattern INPUT = Pattern.compile("\\bin\\s+");
    private static final Pattern OUTPUT = Pattern.compile("\\bout\\s+");
    private static final Pattern INOUT = Pattern.compile("\\binout\\s+");
    private static final Pattern UNIFORM_BLOCK =
            Pattern.compile("(?i)\\buniform\\s+block\\b|\\blayout\\s*\\(\\s*std140\\s*\\)|\\bbuffer\\s+\\w+");
    private static final Pattern FIXED_PIPELINE = Pattern.compile(
            "\\b(gl_ModelViewProjectionMatrix|gl_ModelViewMatrix|gl_ProjectionMatrix|gl_ModelView|gl_NormalMatrix"
                    + "|gl_Vertex|gl_Normal|gl_Color|gl_MultiTexCoord\\d*|gl_TexCoord\\d*|gl_FogCoord|ftransform)\\b");
    private static final Pattern UNIFORM_DECLARATION =
            Pattern.compile("\\buniform\\s+(?:(?:highp|mediump|lowp)\\s+)?(\\w+)\\s+([^;{}]+);");
    private static final Pattern UNIFORM_NAME = Pattern.compile("\\s*(\\w+)\\s*(\\[)?");
    private static final Pattern DIRECTIVE = Pattern.compile("\\s*#\\s*(\\w+)(?:\\s+(\\w+))?.*");
    private static final Pattern LOGICAL_LINE_END = Pattern.compile("\\R");

    private GlShaderSources() {}

    /**
     * Lowers one stage to GLSL 1.20, refusing what the lowering cannot preserve.
     *
     * @param backendId the refusing backend, so a message names it
     */
    static String normalize(Stage stage, String source, String backendId) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("a shader stage needs source");
        }
        String withoutVersion = VERSION.matcher(source).replaceFirst("");
        String code = code(withoutVersion);
        if (UNIFORM_BLOCK.matcher(code).find()) {
            throw UnsupportedCapability.of(CapabilityGroup.STORAGE_BUFFERS, backendId,
                    "a uniform or shader storage block");
        }
        if (INOUT.matcher(code).find()) {
            throw new UnsupportedOperationException("render backend '" + backendId
                    + "' does not support inout shader parameters");
        }
        Matcher fixedPipeline = FIXED_PIPELINE.matcher(code);
        if (fixedPipeline.find()) {
            throw new UnsupportedOperationException("render backend '" + backendId + "' refuses fixed-pipeline input:"
                    + " '" + fixedPipeline.group(1) + "' reads matrices or attributes the backend does not set."
                    + " Send your own with uniforms.mat4(...) and the attributes the layout declares.");
        }
        if (code.contains(API_FLIP_Y_UNIFORM) || code.contains(API_MAIN)) {
            throw new IllegalArgumentException("'" + API_FLIP_Y_UNIFORM + "' and '" + API_MAIN + "' are reserved for"
                    + " the backend's clip-space wrapper and must not be declared by a program");
        }

        StringBuilder out = new StringBuilder(withoutVersion.length() + 32);
        out.append("#version 120\n");
        if (stage == Stage.VERTEX) {
            out.append(INPUT.matcher(withoutVersion).replaceAll("attribute "));
            out = new StringBuilder(OUTPUT.matcher(out).replaceAll("varying "));
        } else if (stage == Stage.FRAGMENT) {
            String inputs = INPUT.matcher(withoutVersion).replaceAll("varying ");
            Matcher outputs = FRAGMENT_OUT.matcher(inputs);
            StringBuilder lowered = new StringBuilder(inputs.length() + 32);
            int end = 0;
            int outputCount = 0;
            while (outputs.find()) {
                if (++outputCount > 1) {
                    throw UnsupportedCapability.of(CapabilityGroup.MULTI_TARGET, backendId,
                            "a fragment shader with more than one output");
                }
                lowered.append(inputs, end, outputs.start());
                lowered.append("#define ").append(outputs.group(1)).append(" gl_FragColor\n");
                end = outputs.end();
            }
            lowered.append(inputs, end, inputs.length());
            out.append(lowered);
        } else {
            throw new IllegalArgumentException("the GL render API only has vertex and fragment stages, not " + stage);
        }
        String normalized = TEXTURE_CALL.matcher(out).replaceAll("texture2D(");
        return stage == Stage.VERTEX ? wrapVulkanMain(normalized) : normalized;
    }

    /**
     * Names and GLSL types of plain uniform declarations, including ones the linker optimizes away.
     *
     * <p>A uniform the compiler dropped because nothing reads it cannot change the picture, so a draw that writes it
     * is not an error; a name that appears in no declaration at all is a typo, and saying so is the difference between
     * a mod that fixes its shader and a mod that wonders why a value never arrives. The linker can answer for the
     * inputs a preprocessed program still reads; inactive ones are only read from unconditional source, at global
     * scope, with a literal type. A macro body, a discarded branch or a macro argument is not a declaration, and a
     * name is a macro only where the directives before the declaration made it one.</p>
     */
    static Map<String, String> declaredUniforms(String... sources) {
        Map<String, String> types = new HashMap<>();
        for (String source : sources) {
            if (source == null) {
                continue;
            }
            collectDeclarations(unconditional(source), types);
        }
        return types;
    }

    /** One directive that changed whether a name is a macro, at the offset of the line that did it. */
    private record MacroChange(int offset, String name, boolean defined) {}

    private record Unconditional(String text, List<MacroChange> changes) {}

    /** What is known about the branch of one open conditional. */
    private enum Branch {
        /** It runs. */
        TAKEN,
        /** It certainly does not: nothing inside it changes anything. */
        SKIPPED,
        /** Its condition could not be read; it is treated as running, because a name it defines may be a macro. */
        UNKNOWN;

        boolean runs() {
            return this != SKIPPED;
        }

        Branch otherwise() {
            return switch (this) {
                case TAKEN -> SKIPPED;
                case SKIPPED -> TAKEN;
                case UNKNOWN -> UNKNOWN;
            };
        }
    }

    /**
     * The source with directive lines and conditional branches blanked out, character for character, and the macro
     * changes a declaration can be affected by, in source order.
     *
     * <p>Only unconditional declarations are read, as before. A directive counts where it stands: a branch that
     * certainly does not run ({@code #if 0}, a false {@code #ifdef}, the {@code #else} of a taken branch, anything
     * nested in them) changes nothing, a running branch changes what the lines after it see, and a branch whose
     * condition cannot be read is treated as running.</p>
     */
    private static Unconditional unconditional(String source) {
        String text = code(source.replace("\\\r\n", "").replace("\\\n", ""));
        char[] plain = new char[text.length()];
        Arrays.fill(plain, ' ');
        List<MacroChange> changes = new ArrayList<>();
        Set<String> macros = new HashSet<>();
        Deque<Branch> branches = new ArrayDeque<>();
        Matcher lines = LOGICAL_LINE_END.matcher(text);
        int from = 0;
        while (from < text.length()) {
            boolean hasEnd = lines.find(from);
            int end = hasEnd ? lines.start() : text.length();
            Matcher directive = DIRECTIVE.matcher(text.substring(from, end));
            if (directive.matches()) {
                String name = directive.group(1);
                String argument = directive.group(2);
                switch (name) {
                    case "if", "ifdef", "ifndef", "elif" -> {
                        Branch previous = "elif".equals(name) ? branches.poll() : null;
                        Branch branch;
                        if (previous == Branch.TAKEN) {
                            branch = Branch.SKIPPED; // an earlier branch of this chain already ran
                        } else if (previous == Branch.UNKNOWN) {
                            branch = Branch.UNKNOWN;
                        } else if ("ifdef".equals(name)) {
                            branch = macros.contains(argument) ? Branch.TAKEN : Branch.SKIPPED;
                        } else if ("ifndef".equals(name)) {
                            branch = macros.contains(argument) ? Branch.SKIPPED : Branch.TAKEN;
                        } else if ("0".equals(argument)) {
                            branch = Branch.SKIPPED;
                        } else if ("1".equals(argument)) {
                            branch = Branch.TAKEN;
                        } else {
                            branch = Branch.UNKNOWN;
                        }
                        branches.push(branch);
                    }
                    case "else" -> {
                        Branch previous = branches.poll();
                        if (previous != null) branches.push(previous.otherwise());
                    }
                    case "endif" -> branches.poll();
                    case "define", "undef" -> {
                        if (argument != null && branches.stream().allMatch(Branch::runs)) {
                            boolean defined = "define".equals(name);
                            if (defined) macros.add(argument); else macros.remove(argument);
                            changes.add(new MacroChange(from, argument, defined));
                        }
                    }
                    default -> { }
                }
            } else if (branches.isEmpty()) {
                text.getChars(from, end, plain, from);
            }
            if (hasEnd) {
                plain[end] = '\n';
                from = lines.end();
            } else {
                from = text.length();
            }
        }
        return new Unconditional(new String(plain), changes);
    }

    private static void collectDeclarations(Unconditional source, Map<String, String> types) {
        String text = source.text();
        int[] nesting = nestingDepth(text);
        List<MacroChange> changes = source.changes();
        Map<String, Boolean> macros = new HashMap<>();
        int applied = 0;
        Matcher declarations = UNIFORM_DECLARATION.matcher(text);
        while (declarations.find()) {
            // A macro argument or a function body can spell "uniform"; only global scope declares an input.
            if (nesting[declarations.start()] != 0) continue;
            // What a macro is here is what the directives before this line made it.
            while (applied < changes.size() && changes.get(applied).offset() < declarations.start()) {
                MacroChange change = changes.get(applied++);
                macros.put(change.name(), change.defined());
            }
            String type = declarations.group(1);
            if (Boolean.TRUE.equals(macros.get(type))) continue; // the type is not written out
            String declarators = declarations.group(2);
            Matcher names = UNIFORM_NAME.matcher(declarators);
            // Commas inside a constructor or array size are not declarator separators.
            int start = 0, depth = 0;
            for (int i = 0; i <= declarators.length(); i++) {
                char ch = i == declarators.length() ? ',' : declarators.charAt(i);
                if (ch == '(' || ch == '[') depth++;
                else if (ch == ')' || ch == ']') depth--;
                else if (ch == ',' && depth == 0) {
                    if (names.region(start, i).lookingAt() && !Boolean.TRUE.equals(macros.get(names.group(1)))) {
                        types.put(names.group(1), names.group(2) == null ? type : type + "[]");
                    }
                    start = i + 1;
                }
            }
        }
    }

    /** Nesting depth at every character: parentheses and braces, so depth zero is global scope. */
    private static int[] nestingDepth(CharSequence code) {
        int[] depth = new int[code.length()];
        int parentheses = 0, braces = 0;
        for (int i = 0; i < code.length(); i++) {
            depth[i] = parentheses + braces;
            switch (code.charAt(i)) {
                case '(' -> parentheses++;
                case ')' -> parentheses = Math.max(0, parentheses - 1);
                case '{' -> braces++;
                case '}' -> braces = Math.max(0, braces - 1);
            }
        }
        return depth;
    }

    /**
     * Renames the mod's entry point and appends the one conversion every API vertex program needs.
     *
     * <p>API shaders write Vulkan clip space: y down and z in {@code [0, w]}. GL expects y up and z in
     * {@code [-w, w]}. The depth conversion is unconditional; the y conversion is enabled only when drawing into
     * the window, because an API render target is stored top-first just like a Vulkan image.</p>
     */
    private static String wrapVulkanMain(String source) {
        int main = findMain(source);
        if (main < 0) {
            throw new IllegalArgumentException("a vertex shader needs a main function");
        }
        String renamed = source.substring(0, main) + API_MAIN + source.substring(main + 4);
        return renamed + "\nuniform int " + API_FLIP_Y_UNIFORM + ";\n"
                + "void main() {\n"
                + "  " + API_MAIN + "();\n"
                + "  gl_Position.z = 2.0 * gl_Position.z - gl_Position.w;\n"
                + "  if (" + API_FLIP_Y_UNIFORM + " != 0) gl_Position.y = -gl_Position.y;\n"
                + "}\n";
    }

    /** Finds the entry-point identifier without matching comments or string literals. */
    private static int findMain(String source) {
        String code = code(source);
        for (int i = 0; i < code.length(); i++) {
            if (!Character.isJavaIdentifierStart(code.charAt(i))) {
                continue;
            }
            int start = i;
            while (i < code.length() && Character.isJavaIdentifierPart(code.charAt(i))) {
                i++;
            }
            if (!code.substring(start, i).equals("main")) {
                i--;
                continue;
            }
            int before = start - 1;
            while (before >= 0 && Character.isWhitespace(code.charAt(before))) {
                before--;
            }
            boolean voidReturn = before >= 3 && code.substring(before - 3, before + 1).equals("void");
            int cursor = i;
            while (cursor < code.length() && Character.isWhitespace(code.charAt(cursor))) {
                cursor++;
            }
            if (voidReturn && cursor < code.length() && code.charAt(cursor) == '(') {
                return start;
            }
            i--;
        }
        return -1;
    }

    /**
     * The source with comments and string literals blanked out, character for character.
     *
     * <p>Same length as the input, so an index found here is an index into the original - which is what lets
     * {@link #findMain(String)} rename the entry point without reparsing. Every pattern that decides something about a
     * shader runs over this rather than over the text, so a commented-out {@code gl_Vertex} is not a refusal and a
     * comment cannot smuggle a declaration past the uniform scan.</p>
     */
    private static String code(String source) {
        StringBuilder out = new StringBuilder(source.length());
        boolean lineComment = false;
        boolean blockComment = false;
        char quote = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (lineComment) {
                out.append(c == '\n' ? '\n' : ' ');
                lineComment = c != '\n';
            } else if (blockComment) {
                if (c == '*' && next == '/') {
                    out.append("  ");
                    i++;
                    blockComment = false;
                } else {
                    out.append(c == '\n' ? '\n' : ' ');
                }
            } else if (quote != 0) {
                if (c == '\\') {
                    out.append("  ");
                    i++;
                } else {
                    out.append(c == '\n' ? '\n' : ' ');
                    quote = c == quote ? 0 : quote;
                }
            } else if (c == '/' && next == '/') {
                out.append("  ");
                i++;
                lineComment = true;
            } else if (c == '/' && next == '*') {
                out.append("  ");
                i++;
                blockComment = true;
            } else if (c == '"' || c == '\'') {
                out.append(' ');
                quote = c;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
