package net.minecraftforge.client.render.vertex;

import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.MeshDesc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * An immutable description of vertex stride, attribute names, offsets, component types and normalization.
 *
 * <p>The {@link CapabilityGroup#CORE} layout is {@code DefaultVertexFormats.POSITION_TEX_COLOR}: 24 bytes
 * per vertex. {@code position} is three floats at byte 0, {@code uv0} two floats at byte 12, and {@code color}
 * four normalized unsigned bytes at byte 20. Integer colour and normal components are normalized (signed
 * normals to {@code [-1, 1]}); positions and texture coordinates are not. Native attribute locations and
 * formats are chosen by the backend.</p>
 *
 * <p><b>Padding elements produce no attribute.</b> {@code PADDING_1B} occupies a byte in the stride and is skipped
 * by GL entirely; it must occupy the byte here too, or every attribute after it lands one byte early.</p>
 *
 * <p><b>Colour bytes are RGBA.</b> A {@code COLOR_4UB} is four bytes in red, green, blue, alpha order. A packed
 * {@code 0xRRGGBB} value must therefore be written high byte first; writing the low byte first produces the
 * blue/red swap that is easy to miss in a white font.</p>
 */
public final class VertexLayout {

    /**
     * One attribute, in the form a vertex input binding needs.
     *
     * @param usage   which attribute this is, in vanilla's terms
     * @param uvIndex element index within the usage (e.g. the texture coordinate set for {@code UV})
     * @param offset  byte offset within the vertex
     * @param count   number of components
     * @param type    the component type vanilla wrote
     * @param normalized whether integer components are scaled to their normalized range
     */
    public record Attribute(VertexFormatElement.EnumUsage usage, int uvIndex, int offset, int count,
            VertexFormatElement.EnumType type, boolean normalized) {

        /** Whether this attribute is fed to the shader at all. */
        public boolean isAttribute() {
            return usage != VertexFormatElement.EnumUsage.PADDING;
        }
    }

    private final int stride;
    private final List<Attribute> attributes;
    private final List<Attribute> shaderAttributes;

    private VertexLayout(int stride, List<Attribute> attributes) {
        this.stride = stride;
        this.attributes = List.copyOf(attributes);
        this.shaderAttributes = this.attributes.stream().filter(Attribute::isAttribute).toList();
    }

    /**
     * Snapshots a vanilla format. Keep the resulting layout, not a mutable format as a cache key.
     *
     * @throws IllegalArgumentException if the format declares the same shader attribute twice
     */
    public static VertexLayout of(VertexFormat format) {
        int stride = format.getSize();
        List<Attribute> attributes = new ArrayList<>(format.getElementCount());
        Set<String> declared = new HashSet<>();
        for (int i = 0; i < format.getElementCount(); i++) {
            VertexFormatElement element = format.getElement(i);
            boolean normalized = isNormalized(element);
            Attribute attribute = new Attribute(element.getUsage(), element.getIndex(), format.getOffset(i),
                    element.getElementCount(), element.getType(), normalized);
            if (attribute.isAttribute() && !declared.add(attributeName(attribute))) {
                throw new IllegalArgumentException("the vertex format " + format + " declares the shader attribute '"
                        + attributeName(attribute) + "' twice");
            }
            attributes.add(attribute);
        }
        return new VertexLayout(stride, attributes);
    }

    private static boolean isNormalized(VertexFormatElement element) {
        return switch (element.getUsage()) {
            case COLOR, NORMAL -> element.getType() != VertexFormatElement.EnumType.FLOAT;
            default -> false;
        };
    }

    /** Bytes per vertex. */
    public int stride() {
        return stride;
    }

    /** Every element, including padding, in declaration order. */
    public List<Attribute> attributes() {
        return attributes;
    }

    /** Only the elements a shader receives, in declaration order. */
    public List<Attribute> shaderAttributes() {
        return shaderAttributes;
    }

    /**
     * The portable name of a shader attribute.
     *
     * <p>The API fixes these names so a shader and a {@link MeshDesc} can agree without a backend-specific location
     * table. Texture coordinate set {@code n} is {@code uvn}; generic elements keep their declaration index.</p>
     */
    public static String attributeName(Attribute attribute) {
        return switch (attribute.usage()) {
            case POSITION -> "position";
            case COLOR -> "color";
            case NORMAL -> "normal";
            case UV -> "uv" + attribute.uvIndex();
            case GENERIC -> "generic" + attribute.uvIndex();
            case MATRIX -> "matrix" + attribute.uvIndex();
            case BLEND_WEIGHT -> "blendWeight" + attribute.uvIndex();
            case PADDING -> throw new IllegalArgumentException("padding is not a shader attribute");
        };
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VertexLayout that)) return false;
        return stride == that.stride && attributes.equals(that.attributes);
    }

    @Override
    public int hashCode() {
        return 31 * stride + attributes.hashCode();
    }
}
