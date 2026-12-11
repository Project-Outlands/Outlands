package net.minecraftforge.fml.common.asm;

import java.net.URL;

import coremodtest.RecordingTransformer;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the wrapper a coremod's transformer is registered through: it hands the transformer what it was given, takes
 * its priority from it, and says which coremod a failure came from.
 *
 * <p>The wrapper loads the transformer through {@link Launch#classLoader}, the way registering it by name did, so the
 * test puts a loader there that can see the test's own classes.
 */
class ASMTransformerWrapperTest {

    private LaunchClassLoader previous;

    @BeforeEach
    void useALoaderThatSeesTheTestClasses() {
        previous = Launch.classLoader;
        Launch.classLoader = new LaunchClassLoader(new URL[0]);
    }

    @AfterEach
    void restoreTheLoader() {
        Launch.classLoader = previous;
    }

    @Test
    void theWrapperHandsTheTransformerWhatItWasGivenAndReturnsItsAnswer() {
        RecordingTransformer.reset();
        RecordingTransformer.answer = new byte[] {9, 8, 7};
        ASMTransformerWrapper.TransformerWrapper wrapper = wrapper();
        byte[] basicClass = {1, 2, 3};

        assertArrayEquals(RecordingTransformer.answer, wrapper.transform("a.Name", "b.Name", basicClass));
        assertEquals("a.Name", RecordingTransformer.name);
        assertEquals("b.Name", RecordingTransformer.transformedName);
        assertSame(basicClass, RecordingTransformer.basicClass);
    }

    @Test
    void thePriorityAndTheDescriptionComeFromTheTransformerAndTheCoremod() {
        RecordingTransformer.reset();
        ASMTransformerWrapper.TransformerWrapper wrapper = wrapper();

        assertEquals(RecordingTransformer.PRIORITY, wrapper.getPriority(), "the wrapper sorts where its transformer says");
        assertTrue(wrapper.toString().contains(RecordingTransformer.class.getName()), wrapper.toString());
        assertTrue(wrapper.toString().contains("examplemod"), wrapper.toString());
    }

    @Test
    void aFailureIsBlamedOnTheCoremod() {
        RecordingTransformer.reset();
        RecordingTransformer.failure = new IllegalStateException("boom");
        ASMTransformerWrapper.TransformerWrapper wrapper = wrapper();

        ASMTransformerWrapper.TransformerException failure = assertThrows(ASMTransformerWrapper.TransformerException.class,
                () -> wrapper.transform("a.Name", "b.Name", new byte[0]));

        assertTrue(failure.getMessage().contains("from coremod examplemod"), failure.getMessage());
        assertSame(RecordingTransformer.failure, failure.getCause(), "the transformer is still the one that failed");
    }

    @Test
    void aTransformerThatCannotBeLoadedFailsWhenTheWrapperIsBuilt() {
        assertThrows(RuntimeException.class,
                () -> new ASMTransformerWrapper.TransformerWrapper("com.example.NotThere", "examplemod"));
    }

    private static ASMTransformerWrapper.TransformerWrapper wrapper() {
        return new ASMTransformerWrapper.TransformerWrapper(RecordingTransformer.class.getName(), "examplemod");
    }
}
