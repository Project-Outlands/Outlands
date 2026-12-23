package net.minecraftforge.client.render.api;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UniformsTest {

    @Test
    void jomlMatricesAreCopiedIntoTheCanonicalFloatRepresentation() {
        CapturingUniforms uniforms = new CapturingUniforms();
        Matrix4f matrix = new Matrix4f().translation(1, 2, 3);
        float[] expected = new float[16];
        matrix.get(expected);

        assertSame(uniforms, uniforms.mat4("uViewProj", matrix));
        assertArrayEquals(expected, uniforms.matrix);

        matrix.zero();
        assertArrayEquals(expected, uniforms.matrix, "the uniform owns its copy before the draw is recorded");
    }

    @Test
    void jomlMatricesCannotBeNull() {
        assertThrows(NullPointerException.class,
                () -> new CapturingUniforms().mat4("uViewProj", (Matrix4fc) null));
    }

    /** Captures the canonical representation produced by the interface's default JOML overload. */
    private static final class CapturingUniforms implements Uniforms {
        private float[] matrix;

        @Override
        public Uniforms mat4(String name, float[] value) {
            matrix = value;
            return this;
        }

        @Override
        public Uniforms texture(String name, Texture texture, Sampler sampler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uniforms vec4(String name, float x, float y, float z, float w) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uniforms vec3(String name, float x, float y, float z) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uniforms vec2(String name, float x, float y) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uniforms f32(String name, float value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uniforms i32(String name, int value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uniforms clear() {
            throw new UnsupportedOperationException();
        }
    }
}
