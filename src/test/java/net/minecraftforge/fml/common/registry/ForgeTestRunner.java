/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.common.registry;

import com.google.common.collect.Sets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.runner.Description;
import org.junit.runner.Runner;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunNotifier;
import org.junit.runners.JUnit4;
import org.junit.runners.model.InitializationError;

import java.io.File;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import top.outlands.foundation.boot.MainThreadExecutor;

/**
 * Uses {@code ResettingClassLoader} to load the test class. Minecraft and Forge
 * classes are loaded using the separate class loader.
 *
 * Use of a separate class loader allows classes to be reloaded for each test
 * class, which is handy when you're testing frameworks that make use of static
 * members.
 *
 * The selective quarantining is required because if the test class and its
 * 'children' are all loaded by a different class loader, then the {@code Test}
 * annotations yield different {@code Class} instances. JUnit then thinks there
 * are no runnable methods, because it looks them up by Class.
 *
 * This is a simplified copy of https://github.com/BinaryTweed/quarantining-test-runner
 * tailored for Minecraft use.
 *
 */
public class ForgeTestRunner extends Runner implements BeforeAllCallback
{
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    @Tag("forge-isolated")
    @ExtendWith(ForgeTestRunner.class)
    public @interface Isolated
    {
    }

    /**
     * Runs the class body on a thread that can talk to SDL, GL and the window.
     *
     * <p>LWJGL's {@code Sys}/{@code Display} marshal window work onto the process's first thread through
     * {@link org.lwjgl.MainThread}, and Foundation's {@code MainThreadExecutor} only treats a thread as the
     * first one while its event loop is running. {@code MainThreadExecutor.start} therefore runs the body on
     * a new thread and turns the calling (JUnit) thread into that event loop: the test sees exactly the thread
     * arrangement the game has, with the body on the "game" side of the marshal.
     */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface MainThread
    {
    }

    private Runner inner;

    public ForgeTestRunner()
    {
    }

    @Override
    public void beforeAll(ExtensionContext context)
    {
        System.setProperty("forge.disableVanillaGameData", "false");
    }

    public ForgeTestRunner(Class<?> testFileClass) throws InitializationError
    {
        Class<? extends Runner> delegateRunningTo = JUnit4.class;

        String testFileClassName = testFileClass.getName();
        String delegateRunningToClassName = delegateRunningTo.getName();

        ResettingClassLoader classLoader = new ResettingClassLoader(testFileClassName, delegateRunningToClassName);

        try
        {
            Class<?> innerRunnerClass = classLoader.loadClass(delegateRunningToClassName);
            Class<?> testClass = classLoader.loadClass(testFileClassName);
            inner = (Runner) innerRunnerClass.getConstructor(Class.class)
                .newInstance(testClass);
        }
        catch (Exception e)
        {
            throw new InitializationError(e);
        }
    }


    @Override
    public Description getDescription()
    {
        return inner.getDescription();
    }

    @Override
    public void run(RunNotifier notifier)
    {
        System.setProperty("forge.disableVanillaGameData", "false");

        Class<?> testClass = inner.getDescription().getTestClass();
        if (testClass == null || !requiresMainThread(testClass))
        {
            inner.run(notifier);
            return;
        }

        // Foundation's executor swallows Throwables from the body thread, so keep the first one and rethrow it here:
        // a broken harness has to fail the class instead of quietly reporting no tests.
        final AtomicReference<Throwable> escaped = new AtomicReference<>();
        MainThreadExecutor.start("ForgeTest-" + testClass.getSimpleName(), () -> {
            try
            {
                inner.run(notifier);
            }
            catch (Throwable thrown)
            {
                escaped.set(thrown);
            }
        });

        Throwable thrown = escaped.get();
        if (thrown instanceof RuntimeException runtimeException)
        {
            throw runtimeException;
        }
        if (thrown != null)
        {
            throw new AssertionError(thrown);
        }
    }

    /**
     * The test class is loaded by {@link ResettingClassLoader} while this runner may be either copy of the class,
     * so the annotation is matched by name instead of by {@code Class} identity.
     */
    private static boolean requiresMainThread(Class<?> testClass)
    {
        for (java.lang.annotation.Annotation annotation : testClass.getAnnotations())
        {
            if (annotation.annotationType().getName().equals(MainThread.class.getName()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * If a class name starts with any of the supplied patterns, it is loaded by
     * <em>this</em> classloader; otherwise it is loaded by the parent classloader.
     */
    private static class ResettingClassLoader extends URLClassLoader
    {
        private final Set<String> quarantinedClassNames;

        /**
         * @param quarantinedClassNames prefixes to match against when deciding how to load a class
         */
        public ResettingClassLoader(String... quarantinedClassNames)
        {
            super(getClassPathURLs().toArray(new URL[0]));
            this.quarantinedClassNames = Sets.newHashSet();
            Collections.addAll(this.quarantinedClassNames, quarantinedClassNames);
            Collections.addAll(this.quarantinedClassNames, "net.minecraft", "net.minecraftforge");
        }


        /**
         * If a class name starts with any of the supplied patterns, it is loaded by
         * <em>this</em> classloader; otherwise it is loaded by the parent classloader.
         *
         * @param name class to load
         */
        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException
        {
            boolean quarantine = false;

            for (String quarantinedPattern : quarantinedClassNames)
            {
                if (name.startsWith(quarantinedPattern))
                {
                    quarantine = true;
                    break;
                }
            }

            if (quarantine)
            {
                return findClass(name);
            }

            return super.loadClass(name);
        }

        private static List<URL> getClassPathURLs() {
            String[] paths = System.getProperty("java.class.path").split(File.pathSeparator);
            List<URL> urls = new ArrayList<>(paths.length);
            try {
                for (String classpath : paths) {
                    urls.add(new File(classpath).toURI().toURL());
                }
            } catch (MalformedURLException e) {
                throw new RuntimeException(e);
            }
            return urls;
        }
    }
}
