package net.minecraftforge.client.render.registry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderCallTest {
    private static final Object RECEIVER = new Object();
    private static final Object SUBJECT = new Object();

    @Test
    void aReportReachesTheExpectationThatWasClaimed() {
        try (RenderCall call = RenderCall.expect(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, RenderView.PREVIEW)) {
            assertFalse(call.handled());
            assertFalse(RenderCall.report(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, true), "nothing was claimed yet");

            assertEquals(RenderView.PREVIEW, RenderCall.take(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT));

            assertTrue(RenderCall.report(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, true));
            assertTrue(call.handled());
            assertFalse(RenderCall.report(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, false), "one report per expectation");
            assertTrue(call.handled());
        }
    }

    @Test
    void aReportForAnotherCallReachesNothing() {
        try (RenderCall call = RenderCall.expect(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, RenderView.PREVIEW)) {
            RenderCall.take(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT);

            assertFalse(RenderCall.report(RenderCall.Entry.ENTITY_BODY, new Object(), SUBJECT, true));
            assertFalse(RenderCall.report(RenderCall.Entry.ENTITY_BODY, RECEIVER, new Object(), true));
            assertFalse(RenderCall.report(RenderCall.Entry.ENTITY_STATIC, RECEIVER, SUBJECT, true));
            assertFalse(call.handled());
        }
    }

    @Test
    void aNestedCallReportsIntoItsOwnExpectation() {
        try (RenderCall outer = RenderCall.expect(RenderCall.Entry.ENTITY_STATIC, RECEIVER, SUBJECT, RenderView.PREVIEW)) {
            RenderCall.take(RenderCall.Entry.ENTITY_STATIC, RECEIVER, SUBJECT);
            // An expectation for a view nobody consumes is not even opened; a real one nests as this one does.
            try (RenderCall inner = RenderCall.expect(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, RenderView.PREVIEW)) {
                RenderCall.take(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT);

                assertTrue(RenderCall.report(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, true));
                assertTrue(inner.handled());
                assertFalse(outer.handled(), "the inner call's report stopped at the inner expectation");
            }

            assertTrue(RenderCall.report(RenderCall.Entry.ENTITY_STATIC, RECEIVER, SUBJECT, false));
            assertFalse(outer.handled());
        }
    }

    @Test
    void aClosedExpectationTakesNoReport() {
        RenderCall call = RenderCall.expect(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, RenderView.PREVIEW);
        RenderCall.take(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT);
        call.close();

        assertFalse(RenderCall.report(RenderCall.Entry.ENTITY_BODY, RECEIVER, SUBJECT, true));
    }
}
