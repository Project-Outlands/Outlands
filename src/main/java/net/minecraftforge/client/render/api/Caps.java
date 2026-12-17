package net.minecraftforge.client.render.api;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * What one backend can do, asked once during {@code preInit} so a mod can decide what to register.
 *
 * <p><b>Groups, not questions.</b> There is deliberately no {@code supportsCompute()}, {@code supportsMrt()},
 * {@code supportsCubeMaps()}: a method per feature grows a method per backend per feature, and the third backend
 * makes every one of them a correctness question. One set of named groups is queried the same way everywhere, and a
 * group that a backend lacks is simply absent from {@link #groups()}.</p>
 *
 * <p><b>A few limits, not a table.</b> Limits are the values a mod has to size something by: how many colour
 * attachments a pass may write, how large a texture may be, and how wide a line may be. Everything else a mod may
 * want to know is either a capability (ask the group) or a number it should not be branching on.</p>
 */
public interface Caps {

    /** The id of the backend answering, the same string {@link UnsupportedCapability#backendId()} reports. */
    String backendId();

    /** The groups this backend implements, as an immutable set. Empty when nothing is installed. */
    Set<CapabilityGroup> groups();

    /** How many colour attachments one pass may write. One or more when {@link CapabilityGroup#CORE} is present. */
    int maxColorAttachments();

    /** The largest texture edge this backend can create, in pixels. */
    int maxTextureSize();

    /** The longest sampler array {@link CapabilityGroup#SAMPLER_ARRAYS} allows, or {@code 0} when it is absent. */
    int maxSamplerArrayLength();

    /** The widest line {@link CapabilityGroup#LINE_WIDTH} allows, or {@code 1} when only one-pixel lines exist. */
    default float maxLineWidth() {
        return 1.0F;
    }

    /** Whether this backend implements {@code group}. */
    default boolean supports(CapabilityGroup group) {
        return groups().contains(group);
    }

    /**
     * Fails with {@link UnsupportedCapability} unless this backend implements {@code group}.
     *
     * <p>The point of the whole capability design: a mod that needs compute says so once, at a moment when failing is
     * legible, instead of drawing nothing on one backend and looking broken.</p>
     */
    default void require(CapabilityGroup group) {
        require(group, "this effect");
    }

    /** The same, with the effect named, so the message says what was being built. */
    default void require(CapabilityGroup group, String what) {
        if (!supports(group)) {
            throw UnsupportedCapability.of(group, backendId(), what);
        }
    }

    /**
     * A declaration, for a backend to answer with.
     *
     * @param backendId the backend's id, which must not be blank
     * @param groups    the groups it implements; copied
     */
    static Caps of(String backendId, Set<CapabilityGroup> groups, int maxColorAttachments, int maxTextureSize,
                   int maxSamplerArrayLength) {
        return of(backendId, groups, maxColorAttachments, maxTextureSize, maxSamplerArrayLength, 1.0F);
    }

    /**
     * A declaration, for a backend to answer with.
     *
     * @param backendId the backend's id, which must not be blank
     * @param groups    the groups it implements; copied
     * @param maxLineWidth the widest supported line, at least one
     */
    static Caps of(String backendId, Set<CapabilityGroup> groups, int maxColorAttachments, int maxTextureSize,
                   int maxSamplerArrayLength, float maxLineWidth) {
        if (backendId == null || backendId.isBlank()) {
            throw new IllegalArgumentException("backendId must not be blank");
        }
        if (groups == null) {
            throw new IllegalArgumentException("groups must not be null: say an empty set when nothing is available,"
                    + " which is a different statement from saying nothing");
        }
        if (maxColorAttachments < 0 || maxTextureSize < 0 || maxSamplerArrayLength < 0
                || !(maxLineWidth >= 1.0F) || !Float.isFinite(maxLineWidth)) {
            throw new IllegalArgumentException("limits must not be negative, and line width must be a finite number"
                    + " at least one: " + maxColorAttachments + ", " + maxTextureSize + ", "
                    + maxSamplerArrayLength + ", " + maxLineWidth);
        }
        Set<CapabilityGroup> copy = groups.isEmpty()
                ? Collections.emptySet() : Collections.unmodifiableSet(EnumSet.copyOf(groups));
        return new Declared(backendId, copy, maxColorAttachments, maxTextureSize, maxSamplerArrayLength, maxLineWidth);
    }

    /** The state before any backend offered an API: nothing available, so nothing claimed. */
    static Caps none() {
        return NONE;
    }

    Caps NONE = of(UnsupportedCapability.NO_BACKEND, Collections.<CapabilityGroup>emptySet(), 0, 0, 0);

    /** A declaration, immutable by construction. */
    record Declared(String backendId, Set<CapabilityGroup> groups, int maxColorAttachments, int maxTextureSize,
                    int maxSamplerArrayLength, float maxLineWidth) implements Caps {

        @Override
        public boolean supports(CapabilityGroup group) {
            return groups.contains(group);
        }
    }
}
