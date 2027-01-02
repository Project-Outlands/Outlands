package net.minecraftforge.client.render.api;

import org.jspecify.annotations.Nullable;

/**
 * A backend refused something, by name.
 *
 * <p><b>Why an exception and not a boolean.</b> {@code if (glcaps.hasCompute())} produces mods that quietly draw less
 * on some machines, which is the failure mode this whole layer exists to end: the effect is missing and the only
 * evidence is a picture that looks slightly wrong. A refusal thrown at {@code preInit} - while the mod is deciding
 * which effects to register - is a mod that does not load, which is a bug report rather than a mystery.</p>
 *
 * <p><b>What the fields are for.</b> A caller that catches this has to be able to say which backend refused and what
 * was asked for, without parsing the message. {@link #capability()} is null when nothing was installed at all, because
 * then there is no capability to name - the absence is the whole answer.</p>
 */
public final class UnsupportedCapability extends UnsupportedOperationException {

    private static final long serialVersionUID = 1L;

    /** The id reported when no backend offers an API: not a backend name, and not one a backend may register. */
    public static final String NO_BACKEND = "none";

    private final @Nullable CapabilityGroup capability;
    private final String backendId;

    private UnsupportedCapability(String message, @Nullable CapabilityGroup capability, String backendId) {
        super(message);
        this.capability = capability;
        this.backendId = backendId;
    }

    /**
     * A capability the backend does not have.
     *
     * <p>The message names the backend because the same mod running on another one may well work: the reader has to be
     * able to tell "this mod needs compute" from "this mod needs compute and you are on the backend that lacks it".</p>
     */
    public static UnsupportedCapability of(CapabilityGroup capability, String backendId) {
        return new UnsupportedCapability(capability + " is not available on render backend '" + backendId + "'",
                capability, backendId);
    }

    /** The same, saying what the caller was trying to build, for a message that reads as a sentence. */
    public static UnsupportedCapability of(CapabilityGroup capability, String backendId, String what) {
        return new UnsupportedCapability(what + " needs " + capability
                + ", which render backend '" + backendId + "' does not provide", capability, backendId);
    }

    /**
     * The backend has the capability, but this path through the API is not written yet.
     *
     * <p>Separate from {@link #of} on purpose: a mod author reading this message is looking at a gap in the loader,
     * not at a limitation of their hardware, and the two deserve different responses.</p>
     */
    public static UnsupportedCapability notYet(String backendId, CapabilityGroup capability, String what) {
        return new UnsupportedCapability(what + " is not implemented on render backend '" + backendId
                + "' yet (" + capability + " is present, this entry point is not)", capability, backendId);
    }

    /**
     * Nothing is installed, so every request is refused.
     *
     * <p>The ordinary state of a launch on the vanilla backend, and of any launch where the render API was not
     * selected. A mod that needs this API cannot run there, and the exception says so at the call site instead of
     * leaving a missing picture or an inert object behind.</p>
     */
    public static UnsupportedCapability noBackend(String what) {
        return new UnsupportedCapability(what + " needs the render API, and no render backend is offering one",
                null, NO_BACKEND);
    }

    /** The capability that was refused, or {@code null} when no backend was installed. */
    public @Nullable CapabilityGroup capability() {
        return capability;
    }

    /** The id of the backend that refused, or {@link #NO_BACKEND}. */
    public String backendId() {
        return backendId;
    }
}
