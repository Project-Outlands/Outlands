package net.minecraftforge.fml.common;

import java.io.File;
import java.util.List;

import com.google.common.eventbus.EventBus;

import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.versioning.VersionParser;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers a mod that has no mod class: the container exists, the declared entry point becomes listeners, and the mod
 * receives lifecycle events through its own channel.
 *
 * <p>The parts worth pinning are the ones a reader would assume work without being told: the container reports the jar
 * as its source (the server side dereferences it), it registers itself as active (otherwise nothing is delivered at
 * all), and it still answers {@code false} to {@link ModContainer#matches} so nothing hands out an instance that was
 * never constructed.
 */
class DeclarativeModContainerTest {

    private static DeclarativeModContainer container(String entrypointClass) {
        return container(entrypointClass, DeclarativeModContainerTest.class.getClassLoader());
    }

    private static DeclarativeModContainer container(String entrypointClass, ClassLoader loader) {
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "declared";
        metadata.name = "Declared";
        metadata.version = "1.0";
        return new DeclarativeModContainer(metadata, new File("/mods/declared.jar"), entrypointClass, loader);
    }

    /**
     * Guava hands a subscriber's exception to the bus's handler and swallows whatever the handler throws, which is why
     * the game's buses report through theirs instead. A test has to read the exception back out of one.
     */
    private static EventBus busThatCaptures(java.util.concurrent.atomic.AtomicReference<Throwable> failure) {
        return new EventBus((exception, context) -> failure.set(exception));
    }

    @Test
    void aModWithoutAModClassCanStillDeclareDependencies() {
        // The annotation was the only source before the jar section existed, so a container with no annotation answered
        // "no dependencies" no matter what its entry said. Its entry is now where they come from, and the sorter reads
        // them from the container - so they have to be answered here rather than inherited as empty.
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "declared";
        metadata.version = "1.0";
        metadata.requiredMods = java.util.Set.of(VersionParser.parseVersionReference("forge@[14.23,)"));
        metadata.dependencies.add(VersionParser.parseVersionReference("after@[1.0,)"));

        DeclarativeModContainer container = new DeclarativeModContainer(metadata, new File("/mods/declared.jar"),
                DeclarativeStubEntrypoint.class.getName(), DeclarativeModContainerTest.class.getClassLoader());

        assertEquals(1, container.getRequirements().size());
        assertEquals("forge", container.getRequirements().iterator().next().getLabel());
        assertEquals(1, container.getDependencies().size());
        assertTrue(container.getDependants().isEmpty());
    }

    @Test
    void theJarIsTheSourceSoTheServerSideCanReadIt() {
        // FMLServerHandler calls source.isDirectory() while scanning resource packs; null would be a null pointer rather
        // than "no resource pack".
        assertNotNull(container(DeclarativeStubEntrypoint.class.getName()).getSource());
    }

    @Test
    void thereIsNoModObjectAndNothingFindsOne() {
        DeclarativeModContainer container = container(DeclarativeStubEntrypoint.class.getName());

        assertEquals(null, container.getMod());
        assertFalse(container.matches(new Object()));

    }

    @Test
    void anInstanceLessModIsNotReportedAsAFailedConstruction() {
        // LoadController.buildModObjectList reports a severe error for containers that answer false here. A declarative
        // mod has no mod object on purpose, so answering the default (getMod() != null) would make every such mod load
        // and then be flagged as broken.
        assertTrue(container(DeclarativeStubEntrypoint.class.getName()).hasInstance());
    }

    @Test
    void registeringTheBusMakesTheModActive() {
        // Returning false would leave the mod out of the active list, which makes every listener below unreachable.
        assertTrue(container(DeclarativeStubEntrypoint.class.getName()).registerBus(new EventBus(), null));
    }

    @Test
    void theEntrypointIsLoadedByTheFirstLifecycleEventNotAtRegistration() {
        // Registration runs while the mod list is built, which is before Loader has put the mod jars and their bundled
        // libraries on the class path. A loader that only knows the entry point once it is "on the class path" is what
        // the mod class loader is at that point, and asking it then would leave the class remembered as missing.
        DeclarativeStubEntrypoint.reset();
        var onClasspath = new java.util.concurrent.atomic.AtomicBoolean();
        ClassLoader loader = new ClassLoader(DeclarativeModContainerTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!onClasspath.get() && name.equals(DeclarativeStubEntrypoint.class.getName())) {
                    throw new ClassNotFoundException(name);
                }
                return super.loadClass(name, resolve);
            }
        };
        DeclarativeModContainer container = container(DeclarativeStubEntrypoint.class.getName(), loader);
        EventBus channel = new EventBus();

        container.registerBus(channel, null);
        assertTrue(DeclarativeStubEntrypoint.PHASES.isEmpty(), "registration must not load the entry point");

        onClasspath.set(true);
        channel.post(new FMLPreInitializationEvent(null, null));
        assertTrue(DeclarativeStubEntrypoint.PHASES.contains("FMLPreInitializationEvent"),
                "the first lifecycle event loads it and is delivered: " + DeclarativeStubEntrypoint.PHASES);
    }

    @Test
    void lifecycleEventsReachTheEntrypointThroughItsOwnChannel() {
        DeclarativeStubEntrypoint.reset();
        DeclarativeModContainer container = container(DeclarativeStubEntrypoint.class.getName());
        EventBus channel = new EventBus();
        container.registerBus(channel, null);

        channel.post(new FMLPreInitializationEvent(null, null));

        // Both handlers fire: one declared for the base type, one for the concrete phase.
        assertTrue(DeclarativeStubEntrypoint.PHASES.contains("FMLPreInitializationEvent"),
                DeclarativeStubEntrypoint.PHASES.toString());
        assertTrue(DeclarativeStubEntrypoint.PHASES.contains("special:FMLPreInitializationEvent"),
                DeclarativeStubEntrypoint.PHASES.toString());
    }

    @Test
    void anEntrypointThatDoesNotImplementTheInterfaceFailsWithBothNames() {
        DeclarativeModContainer container = container(String.class.getName());
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        EventBus channel = busThatCaptures(failure);
        container.registerBus(channel, null);

        channel.post(new FMLPreInitializationEvent(null, null));

        assertTrue(failure.get() instanceof LoaderException, String.valueOf(failure.get()));
        assertTrue(failure.get().getMessage().contains(String.class.getName()), failure.get().getMessage());
        assertTrue(failure.get().getMessage().contains("declared"), failure.get().getMessage());
        assertTrue(failure.get().getMessage().contains("IDeclarativeEntrypoint"), failure.get().getMessage());
    }

    @Test
    void aMissingEntrypointClassFailsAndNamesTheJar() {
        DeclarativeModContainer container = container("com.example.NotThere");
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        EventBus channel = busThatCaptures(failure);
        container.registerBus(channel, null);

        channel.post(new FMLPreInitializationEvent(null, null));

        assertTrue(failure.get() instanceof LoaderException, String.valueOf(failure.get()));
        assertTrue(failure.get().getMessage().contains("com.example.NotThere"), failure.get().getMessage());
        assertTrue(failure.get().getMessage().contains("declared.jar"), failure.get().getMessage());
    }
}
