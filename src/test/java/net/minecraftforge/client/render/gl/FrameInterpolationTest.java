package net.minecraftforge.client.render.gl;

import net.minecraft.client.Minecraft;
import net.minecraftforge.client.render.testing.ItemRenderFixture;
import net.minecraftforge.client.render.vertex.FrameViews;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// The fixture makes itself Minecraft.getMinecraft(); this runner keeps that singleton out of the shared test JVM.
@RunWith(ForgeTestRunner.class)
public class FrameInterpolationTest {
    @Test
    public void theSelectionIsTheFrozenValueOnlyWhilePaused() {
        assertEquals(0.25f, FrameViews.interpolation(true, 0.25f, 0.9f));
        assertEquals(0.9f, FrameViews.interpolation(false, 0.25f, 0.9f));
        assertEquals(0.0f, FrameViews.interpolation(true, 0.0f, 0.0f));
    }

    @Test
    public void theClientReportsTheFrameInterpolationAndTheLegacyTimerSeparately() throws Exception {
        try (var fixture = new ItemRenderFixture()) {
            checkClock(fixture, Minecraft.getMinecraft()::getFramePartialTicks);
        }
    }

    /**
     * Also run against the installed GL frameView(), without replacing its supplier or establishing a camera. The
     * client reports two different values: a reader wired to the frame getter has to see one, the legacy getter
     * the other. The real pause fields and the game loop are the client's own business.
     */
    static void checkClock(ItemRenderFixture fixture, Supplier<Float> interpolation) {
        Minecraft client = Minecraft.getMinecraft();
        assertNull(client.world);
        for (float held : new float[] {0.25f, 0.625f}) {
            for (float live : new float[] {0.18f, 0.9f, 0.05f}) {
                fixture.setTicks(live, held);
                assertEquals(live, client.getRenderPartialTicks(), "legacy timer while paused");
                assertEquals(held, interpolation.get(), "render interpolation while paused");
            }
            fixture.setTicks(0.72f, 0.72f);
            assertEquals(0.72f, interpolation.get(), "resumed render interpolation");
        }
    }
}
