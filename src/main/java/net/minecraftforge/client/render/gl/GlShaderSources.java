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
 * compiled into a different effect.</p>
 */
final class GlShaderSources {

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
        return TEXTURE_CALL.matcher(out).replaceAll("texture2D(");
    }
}
