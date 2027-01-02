package net.minecraftforge.client.render.api;

import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * The values one draw sends to its program, written by name.
 *
 * <p><b>By name, because the alternative is by offset.</b> A mod that had to compute std140 offsets would be a mod
 * implementing half a shader compiler, and the offsets would change with the backend. The name is the one in the
 * source, not a native binding or location.</p>
 *
 * <p><b>Textures are bound here too.</b> {@code uniforms.texture("albedo", tex, sampler)} binds the sampler called
 * {@code albedo} in the shader. Binding it anywhere else would split "what the draw reads" into two places, and the
 * second place would be the one that goes stale.</p>
 *
 * <p><b>Render thread only.</b> A draw takes the current values and bindings without clearing them. Reuse
 * this object after submission; {@link #clear()} starts afresh. Unset numbers default to zero and unset samplers
 * to white, never to values from an earlier draw. At submission, even for an anchored pass, the name must be
 * declared and the setter must match its type. A correctly typed write to an input optimized away by the
 * compiler has no effect on the draw. An inactive sampler consumes no texture unit; the draw does not access
 * its image or retain it for replay.</p>
 */
public interface Uniforms {

    /** Binds a texture to the sampler of this name; a null sampler means the texture's own defaults. */
    Uniforms texture(String name, Texture texture, @Nullable Sampler sampler);

    /** Copies a {@code mat4} from 16 floats in column-major order. */
    Uniforms mat4(String name, float[] value);

    /**
     * The same matrix, read directly from JOML.
     *
     * <p>The default implementation converts to the canonical sixteen-float representation. Backends may override it
     * to copy straight into their own storage without an intermediate array visible to the caller.</p>
     *
     * @param value the matrix to copy
     */
    default Uniforms mat4(String name, Matrix4fc value) {
        Objects.requireNonNull(value, "value");
        return mat4(name, value.get(new float[16]));
    }

    Uniforms vec4(String name, float x, float y, float z, float w);

    Uniforms vec3(String name, float x, float y, float z);

    Uniforms vec2(String name, float x, float y);

    Uniforms f32(String name, float value);

    Uniforms i32(String name, int value);

    /** Forgets every write, so one instance can be filled again for the next draw. */
    Uniforms clear();
}
