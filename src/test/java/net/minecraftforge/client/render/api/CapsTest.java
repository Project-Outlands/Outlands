package net.minecraftforge.client.render.api;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a capability declaration says, and what asking for a missing one does.
 *
 * <p>The failure this pins is the one the whole capability design exists to prevent: a mod that needs compute running
 * on a backend without it and quietly drawing less. So the tests are about refusal being loud, named, and cheap to
 * catch by field rather than by message.</p>
 */
class CapsTest {

    @Test
    void aDeclaredGroupIsSupportedAndOthersAreNot() {
        Caps caps = Caps.of("vulkan", EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.DEPTH_AS_TEXTURE), 1, 16384, 0);

        assertTrue(caps.supports(CapabilityGroup.CORE));
        assertTrue(caps.supports(CapabilityGroup.DEPTH_AS_TEXTURE));
        assertFalse(caps.supports(CapabilityGroup.COMPUTE), "an absent group is absent, not a hint to approximate");
        assertEquals("vulkan", caps.backendId());
        assertEquals(1, caps.maxColorAttachments());
        assertEquals(1.0F, caps.maxLineWidth(), "the old declaration defaults to one-pixel lines");
    }

    @Test
    void vanillaTextureImportIsANamedCapabilityRatherThanPartOfCore() {
        Caps coreOnly = Caps.of("test", EnumSet.of(CapabilityGroup.CORE), 1, 16384, 0);
        Caps withVanilla = Caps.of("test", EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.VANILLA_TEXTURES),
                1, 16384, 0);

        assertFalse(coreOnly.supports(CapabilityGroup.VANILLA_TEXTURES));
        assertTrue(withVanilla.supports(CapabilityGroup.VANILLA_TEXTURES));
        assertThrows(UnsupportedCapability.class,
                () -> coreOnly.require(CapabilityGroup.VANILLA_TEXTURES, "importing a resource-pack texture"));
    }

    @Test
    void requiringAMissingGroupThrowsAndNamesBothTheGroupAndTheBackend() {
        Caps caps = Caps.of("vanilla-gl", Set.of(), 1, 16384, 0);

        UnsupportedCapability refused = assertThrows(UnsupportedCapability.class,
                () -> caps.require(CapabilityGroup.COMPUTE));

        assertEquals(CapabilityGroup.COMPUTE, refused.capability());
        assertEquals("vanilla-gl", refused.backendId());
        assertTrue(refused.getMessage().contains("COMPUTE"), refused.getMessage());
        assertTrue(refused.getMessage().contains("vanilla-gl"), refused.getMessage());
    }

    @Test
    void requiringAPresentGroupDoesNothing() {
        Caps caps = Caps.of("vulkan", EnumSet.of(CapabilityGroup.CORE), 1, 16384, 0);
        caps.require(CapabilityGroup.CORE);
        caps.require(CapabilityGroup.CORE, "the terrain pass");
    }

    @Test
    void theEffectIsNamedInTheRefusal() {
        Caps caps = Caps.of("vulkan", EnumSet.of(CapabilityGroup.CORE), 1, 16384, 0);

        UnsupportedCapability refused = assertThrows(UnsupportedCapability.class,
                () -> caps.require(CapabilityGroup.MULTI_TARGET, "a deferred G-buffer"));

        assertTrue(refused.getMessage().contains("a deferred G-buffer"), refused.getMessage());
        assertEquals(CapabilityGroup.MULTI_TARGET, refused.capability());
    }

    @Test
    void aDeclarationCopiesItsGroupsAndCannotBeWidenedLater() {
        Set<CapabilityGroup> groups = EnumSet.of(CapabilityGroup.CORE);
        Caps caps = Caps.of("vulkan", groups, 1, 16384, 0);

        groups.add(CapabilityGroup.COMPUTE);

        assertFalse(caps.supports(CapabilityGroup.COMPUTE), "the caller's set must not be the declaration");
        assertThrows(UnsupportedOperationException.class, () -> caps.groups().add(CapabilityGroup.COMPUTE),
                "a declaration is read by mods; it must not be writable by one");
    }

    @Test
    void lineWidthLimitIsDeclaredAndValidated() {
        Caps caps = Caps.of("vanilla-gl", EnumSet.of(CapabilityGroup.CORE, CapabilityGroup.LINE_WIDTH),
                1, 16384, 0, 8.5F);

        assertTrue(caps.supports(CapabilityGroup.LINE_WIDTH));
        assertEquals(8.5F, caps.maxLineWidth());
        assertThrows(IllegalArgumentException.class,
                () -> Caps.of("vanilla-gl", Set.of(CapabilityGroup.CORE), 1, 16384, 0, 0.5F));
        assertThrows(IllegalArgumentException.class,
                () -> Caps.of("vanilla-gl", Set.of(CapabilityGroup.CORE), 1, 16384, 0, Float.NaN));
    }

    @Test
    void theEmptyAnswerClaimsNothing() {
        Caps none = Caps.none();

        assertSame(none, Caps.none());
        assertTrue(none.groups().isEmpty());
        assertEquals(UnsupportedCapability.NO_BACKEND, none.backendId());
        assertFalse(none.supports(CapabilityGroup.CORE), "nothing is installed, so nothing is available");
        assertEquals(0, none.maxColorAttachments());
        assertEquals(1.0F, none.maxLineWidth(), "no backend still has the ordinary one-pixel line state");
    }

    @Test
    void aDeclarationWithNonsenseIsRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> Caps.of(" ", Set.of(), 1, 1, 0), "a blank id names nothing");
        assertThrows(IllegalArgumentException.class, () -> Caps.of("vulkan", Set.of(), -1, 1, 0),
                "a negative limit would read as a measurement");
        assertThrows(IllegalArgumentException.class, () -> Caps.of("vulkan", Set.of(), 1, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> Caps.of("vulkan", null, 1, 1, 0),
                "a declaration needs groups, even an empty set: absent is a statement, silent is not");
    }
}
