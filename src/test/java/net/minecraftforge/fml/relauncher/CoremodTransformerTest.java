package net.minecraftforge.fml.relauncher;

import coremodtest.RecordingTransformer;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.outlands.foundation.TransformerDelegate;
import top.outlands.foundation.boot.TransformerHolder;

import java.net.URL;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers what a coremod's transformer is registered as, and what it is called when it fails: the transformer itself,
 * named after the coremod that registered it.
 *
 * <p>The transformer is loaded through {@link Launch#classLoader}, the way registering it by name did, so the test
 * puts a loader there that can see the test's own classes.
 */
class CoremodTransformerTest {

    private LaunchClassLoader previousLoader;
    private List<IClassTransformer> previousTransformers;

    @BeforeEach
    void useALoaderThatSeesTheTestClasses() {
        this.previousLoader = Launch.classLoader;
        Launch.classLoader = new LaunchClassLoader(new URL[0]);
        this.previousTransformers = TransformerHolder.transformers;
        TransformerHolder.transformers = new CopyOnWriteArrayList<>();
    }

    @AfterEach
    void restoreTheLoaderAndTheChain() {
        Launch.classLoader = this.previousLoader;
        TransformerHolder.transformers = this.previousTransformers;
    }

    @Test
    void aCoremodsTransformerIsRegisteredAsItselfAndNamedAfterTheCoremod() {
        CoreModManager.registerCoremodTransformer(RecordingTransformer.class.getName(), "examplemod");

        assertEquals(1, TransformerDelegate.getTransformers().size(), "the transformer is registered once, as itself");
        IClassTransformer registered = TransformerDelegate.getTransformers().get(0);
        assertInstanceOf(RecordingTransformer.class, registered);
        assertEquals(RecordingTransformer.PRIORITY, registered.getPriority(), "the chain sorts it where the transformer says");
        assertEquals("coremod examplemod", TransformerDelegate.describe(registered));
    }

    @Test
    void anotherInstanceOfTheSameClassIsNamedAfterTheCoremodToo() {
        CoreModManager.registerCoremodTransformer(RecordingTransformer.class.getName(), "examplemod");

        assertEquals("coremod examplemod", TransformerDelegate.describe(new RecordingTransformer()));
    }

    @Test
    void aTransformerThatCannotBeLoadedFailsWhenItIsRegistered() {
        assertThrows(RuntimeException.class,
                () -> CoreModManager.registerCoremodTransformer("com.example.NotThere", "examplemod"));

        assertTrue(TransformerDelegate.getTransformers().isEmpty(), "nothing is registered for a transformer that is not there");
    }

    @Test
    void aTransformerNobodyRegisteredIsNotNamed() {
        assertNull(TransformerDelegate.describe(new Unregistered()));
    }

    @Test
    void mixinsOwnTransformersAreNotNamed() {
        assertTrue(CoreModManager.CoremodTransformerInfo.isMixinsOwn(org.spongepowered.asm.launch.MixinTweaker.class));
        assertFalse(CoreModManager.CoremodTransformerInfo.isMixinsOwn(RecordingTransformer.class));
    }

    static final class Unregistered implements IClassTransformer {
        @Override
        public byte[] transform(String name, String transformedName, byte[] basicClass) {
            return basicClass;
        }
    }
}
