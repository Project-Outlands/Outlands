package net.minecraftforge.client.render.gui.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlushPolicyTest {
    @Test
    void flushesOnlyWhenQueuedQuadsCannotJoinTheAcceptedState() {
        FlushPolicy policy = new FlushPolicy();
        Object image = new Object();
        FlushPolicy.Key key = new FlushPolicy.Key(image, 0, 0, null);

        assertFalse(policy.shouldFlush(key, 0, 64));
        assertFalse(policy.shouldFlush(key, 1, 64));
        policy.accept(key);
        assertFalse(policy.shouldFlush(key, 1, 64));
        assertTrue(policy.shouldFlush(new FlushPolicy.Key(new Object(), 0, 0, null), 1, 64));
        assertTrue(policy.shouldFlush(new FlushPolicy.Key(image, 1, 0, null), 1, 64));
        assertTrue(policy.shouldFlush(new FlushPolicy.Key(image, 0, 1, null), 1, 64));
        assertTrue(policy.shouldFlush(new FlushPolicy.Key(image, 0, 0, new GuiScale.PixelRect(0, 0, 1, 1)), 1, 64));
    }

    @Test
    void capacityForcesAFlushEvenWhenStateMatches() {
        FlushPolicy policy = new FlushPolicy();
        FlushPolicy.Key key = new FlushPolicy.Key(new Object(), 0, 0, null);
        policy.accept(key);
        assertTrue(policy.shouldFlush(key, 64, 64));
        assertFalse(policy.shouldFlush(key, 63, 64));
    }

    @Test
    void resetForgetsTheAcceptedState() {
        FlushPolicy policy = new FlushPolicy();
        FlushPolicy.Key key = new FlushPolicy.Key(new Object(), 0, 0, null);
        policy.accept(key);
        policy.reset();
        assertFalse(policy.shouldFlush(new FlushPolicy.Key(new Object(), 1, 1, null), 1, 64));
    }
}
