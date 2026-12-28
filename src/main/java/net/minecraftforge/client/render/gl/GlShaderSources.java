package net.minecraftforge.client.render.gl;

import net.minecraftforge.client.render.api.Stage;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The small GLSL compatibility surface accepted by the GL backend.
 *
 * <p>The portable contract is the stage shape and the attribute/uniform names, not a particular GLSL version. The
 * GL backend therefore accepts the modern spellings used by the other backend ({@code in}, {@code out},
 * {@code texture}) and lowers them to GLSL 1.20, the highest version every GL 2.1 compatibility context is required to
 * provide. Constructs whose semantics cannot be preserved by that lowering are refused by name instead of being
 * compiled into a different effect. API vertex shaders are wrapped to convert Vulkan clip space to GL's; the
 * wrapper's {@code uOutlandsApiFlipY} uniform is set per draw by the backend.</p>
 */
final class GlShaderSources {

    static final String API_FLIP_Y_UNIFORM = "uOutlandsApiFlipY";

    private static final Pattern VERSION = Pattern.compile("(?m)^\\s*#version[^\\r\\n]*(?:\\r?\\n|$)");
    private static final Pattern FRAGMENT_OUT =
            Pattern.compile("(?m)^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?out\\s+vec4\\s+(\\w+)\\s*;\\s*(?:\\r?\\n|$)");
    private static final Pattern TEXTURE_CALL = Pattern.compile("\\btexture\\s*\\(");
    private static final Pattern INPUT = Pattern.compile("\\bin\\s+");
    private static final Pattern OUTPUT = Pattern.compile("\\bout\\s+");
    private static final Pattern INOUT = Pattern.compile("\\binout\\s+");

    private GlShaderSources() {}

    static String normalize(Stage stage, String source) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("a shader stage needs source");
        }
        String withoutVersion = VERSION.matcher(source).replaceFirst("");
        if (Pattern.compile("(?i)\\buniform\\s+block\\b|\\blayout\\s*\\(\\s*std140\\s*\\)|\\bbuffer\\s+\\w+")
                .matcher(withoutVersion).find()) {
            throw new UnsupportedOperationException("the GL render API supports GLSL 1.20 uniforms, not uniform or"
                    + " shader storage blocks");
        }
        if (INOUT.matcher(withoutVersion).find()) {
            throw new UnsupportedOperationException("the GL render API does not support inout shader parameters");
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
                    throw new UnsupportedOperationException("the GL render API supports one fragment output;"
                            + " multiple colour attachments need MULTI_TARGET");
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
        String renamed = source.substring(0, main) + "outlandsApiMain" + source.substring(main + 4);
        return renamed + "\nuniform int " + API_FLIP_Y_UNIFORM + ";\n"
                + "void main() {\n"
                + "  outlandsApiMain();\n"
                + "  gl_Position.z = 2.0 * gl_Position.z - gl_Position.w;\n"
                + "  if (" + API_FLIP_Y_UNIFORM + " != 0) gl_Position.y = -gl_Position.y;\n"
                + "}\n";
    }

    /** Finds the entry-point identifier without matching comments or string literals. */
    private static int findMain(String source) {
        boolean lineComment = false;
        boolean blockComment = false;
        char quote = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (lineComment) {
                if (c == '\n') lineComment = false;
                continue;
            }
            if (blockComment) {
                if (c == '*' && next == '/') {
                    blockComment = false;
                    i++;
                }
                continue;
            }
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '/' && next == '/') {
                lineComment = true;
                i++;
            } else if (c == '/' && next == '*') {
                blockComment = true;
                i++;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isJavaIdentifierStart(c)) {
                int start = i++;
                while (i < source.length() && Character.isJavaIdentifierPart(source.charAt(i))) i++;
                if (source.substring(start, i).equals("main")) {
                    int before = start - 1;
                    while (before >= 0 && Character.isWhitespace(source.charAt(before))) before--;
                    boolean voidReturn = before >= 3 && source.substring(before - 3, before + 1).equals("void");
                    int cursor = i;
                    while (cursor < source.length() && Character.isWhitespace(source.charAt(cursor))) cursor++;
                    if (voidReturn && cursor < source.length() && source.charAt(cursor) == '(') return start;
                }
                i--;
            }
        }
        return -1;
    }
}
