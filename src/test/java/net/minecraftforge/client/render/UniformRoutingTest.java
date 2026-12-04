package net.minecraftforge.client.render;

import net.minecraftforge.client.render.shader.GlShaders;
import net.minecraftforge.client.render.shim.ShimGl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The uniform writes the shim is handed have to reach the program's block.
 *
 * <p><b>Why this test exists.</b> The backend has carried matrix and integer-vector uniforms since it grew the
 * program's own block: the write goes to the uniform's own offset, in the std140 layout, and GL's transpose flag is
 * honoured. The shim, though, dropped every one of them - so a mod that set a matrix uniform read a zero matrix in
 * its shader. Nothing said so: the value was simply never written, and the picture that came out was wrong rather
 * than broken.</p>
 *
 * <p>The users are measured, not hypothetical: LibrarianLib's boolean-vector uniforms, and the matrix uniforms of
 * CodeChickenLib, ThaumcraftFix, celeritas and fluxloading.</p>
 */
class UniformRoutingTest {

    @BeforeEach
    void selectANonGlBackend() {
        NonGlTestBackend.select();
    }

    @AfterEach
    void restoreTheRealGlPath() {
        NonGlTestBackend.restore();
    }

    /** A program with one matrix uniform and one integer vector, linked and in use. */
    private static int programWith(String matrixName, String vectorName) {
        int vertex = ShimGl.glCreateShader(GlShaders.VERTEX_SHADER);
        ShimGl.glShaderSource(vertex, """
                #version 120
                attribute vec4 Position;
                uniform mat4 %s;
                void main() { gl_Position = %s * Position; }
                """.formatted(matrixName, matrixName));
        ShimGl.glCompileShader(vertex);

        int fragment = ShimGl.glCreateShader(GlShaders.FRAGMENT_SHADER);
        ShimGl.glShaderSource(fragment, """
                #version 120
                uniform vec4 %s;
                void main() { gl_FragColor = %s; }
                """.formatted(vectorName, vectorName));
        ShimGl.glCompileShader(fragment);

        int program = ShimGl.glCreateProgram();
        ShimGl.glAttachShader(program, vertex);
        ShimGl.glAttachShader(program, fragment);
        ShimGl.glLinkProgram(program);
        ShimGl.glUseProgram(program);
        return program;
    }

    private static ByteBuffer block(int program) {
        return ByteBuffer.wrap(GlShaders.program(program).blockBytes()).order(ByteOrder.nativeOrder());
    }

    @Test
    void aMatrixUniformTheShimIsGivenReachesTheBlock() {
        int program = programWith("ProjMat", "ColorModulate");
        int location = ShimGl.glGetUniformLocation(program, "ProjMat");
        assertTrue(location > 0, "the uniform is found");

        float[] columnMajor = new float[16];
        for (int i = 0; i < 16; i++) {
            columnMajor[i] = i;
        }
        ShimGl.glUniformMatrix4(location, false, FloatBuffer.wrap(columnMajor));

        ByteBuffer bytes = block(program);
        for (int i = 0; i < 16; i++) {
            assertEquals(i, bytes.getFloat(i * 4), "element " + i + " is where column-major puts it");
        }
    }

    @Test
    void anIntegerVectorTheShimIsGivenReachesTheBlock() {
        int program = programWith("ProjMat", "ColorModulate");
        int location = ShimGl.glGetUniformLocation(program, "ColorModulate");
        assertTrue(location > 0, "the uniform is found");

        // The scalar spelling of an integer vector, which is the ARB form and the core form both use.
        ShimGl.glUniform4i(location, 7, -9, 11, 13);

        ByteBuffer bytes = block(program);
        assertEquals(7, bytes.getInt(0), "the first component");
        assertEquals(-9, bytes.getInt(4), "the second");
        assertEquals(11, bytes.getInt(8), "the third");
        assertEquals(13, bytes.getInt(12), "the fourth");
    }

    @Test
    void theTwoComponentIntegerFormIsCarriedToo() {
        int program = programWith("ProjMat", "Flags");
        int location = ShimGl.glGetUniformLocation(program, "Flags");
        assertTrue(location > 0, "the uniform is found");

        ShimGl.glUniform2i(location, 5, 6);

        ByteBuffer bytes = block(program);
        assertEquals(5, bytes.getInt(0), "the first component");
        assertEquals(6, bytes.getInt(4), "the second");
    }
}
