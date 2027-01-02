package net.minecraftforge.client.render.gl;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Timer;
import net.minecraftforge.client.render.testing.ItemRenderFixture;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class FrameInterpolationTest {
    @Test
    void renderInterpolationFreezesButTheLegacyGetterRemainsLive() throws Exception {
        try (var fixture = new ItemRenderFixture()) {
            checkClock(Minecraft.getMinecraft()::getFramePartialTicks);
        }
    }

    /** Also run against the installed GL frameView(), without replacing its supplier or establishing a camera. */
    static void checkClock(Supplier<Float> interpolation) throws ReflectiveOperationException {
        Minecraft client = Minecraft.getMinecraft();
        assertNull(client.world);
        var fields = MethodHandles.privateLookupIn(Minecraft.class, MethodHandles.lookup());
        Timer timer = (Timer) fields.findVarHandle(Minecraft.class, "timer", Timer.class).get(client);
        var paused = fields.findVarHandle(Minecraft.class, "isGamePaused", boolean.class);
        var frozen = fields.findVarHandle(Minecraft.class, "renderPartialTicksPaused", float.class);
        for (float held : new float[] {0.25f, 0.625f}) {
            frozen.set(client, held);
            paused.set(client, true);
            for (float live : new float[] {0.18f, 0.9f, 0.05f}) {
                timer.renderPartialTicks = live;
                assertEquals(live, client.getRenderPartialTicks(), "legacy timer while paused");
                assertEquals(held, interpolation.get(), "render interpolation while paused");
            }
            paused.set(client, false);
            timer.renderPartialTicks = 0.72f;
            assertEquals(0.72f, interpolation.get(), "resumed render interpolation");
        }
    }
}
