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

package net.minecraftforge.client.model;

import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.ModelLoader.VanillaLoader;
import net.minecraftforge.client.model.ModelLoader.VariantLoader;
import net.minecraftforge.client.model.b3d.B3DLoader;
import net.minecraftforge.client.model.obj.OBJLoader;
import net.minecraftforge.common.animation.ITimeValue;
import net.minecraftforge.common.model.animation.AnimationStateMachine;
import net.minecraftforge.common.model.animation.IAnimationStateMachine;
import net.minecraftforge.fml.common.FMLLog;

import com.google.common.base.Joiner;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Maps;
import com.google.common.collect.Queues;
import com.google.common.collect.Sets;

/*
 * Central hub for custom model loaders.
 */
public class ModelLoaderRegistry
{
    private static final Set<ICustomModelLoader> loaders = Sets.newHashSet();
    /**
     * The loaders as they were when the last one registered, so a load can walk them without a lock while a mod
     * registers another. The order is the set's own, which is what decides which loader gets a model when two of them
     * want it.
     */
    private static volatile ICustomModelLoader[] loaderSnapshot = new ICustomModelLoader[0];
    private static final Map<ResourceLocation, IModel> cache = new ConcurrentHashMap<>();
    /**
     * The chain of models being loaded, one per thread: it is a stack, and a stack shared by two threads mixes two
     * chains - which turns a circular dependency check into a coin toss.
     */
    private static final ThreadLocal<Deque<ResourceLocation>> loadingModels =
        ThreadLocal.withInitial(Queues::newArrayDeque);
    private static final Set<ResourceLocation> textures = ConcurrentHashMap.newKeySet();
    private static final Map<ResourceLocation, ResourceLocation> aliases = new ConcurrentHashMap<>();
    /** Held while a loader that is not known to be thread safe is running, so that only one of them runs at a time. */
    private static final Object unsafeLoaderLock = new Object();
    /**
     * The loader that wants a location, remembered so that the same question is not asked twice under the lock: the
     * loaders that are not known to be thread safe are asked one at a time, and a mod's loader can take a file lookup
     * to answer. {@link #NO_LOADER} stands for "none of them".
     */
    private static final Map<ResourceLocation, Object> loaderCache = new ConcurrentHashMap<>();
    private static final Object NO_LOADER = new Object();
    /** How many times a location was asked about, counted against how many different locations there were. */
    private static final java.util.concurrent.atomic.AtomicLong loaderQuestions = new java.util.concurrent.atomic.AtomicLong();

    private static IResourceManager manager;

    // Forge built-in loaders
    static
    {
        registerLoader(B3DLoader.INSTANCE);
        registerLoader(OBJLoader.INSTANCE);
        registerLoader(ModelFluid.FluidLoader.INSTANCE);
        registerLoader(ItemLayerModel.Loader.INSTANCE);
        registerLoader(MultiLayerModel.Loader.INSTANCE);
        registerLoader(ModelDynBucket.LoaderDynBucket.INSTANCE);
    }

    /*
     * Makes system aware of your loader.
     */
    public static void registerLoader(ICustomModelLoader loader)
    {
        synchronized (loaders)
        {
            loaders.add(loader);
            loaderSnapshot = loaders.toArray(new ICustomModelLoader[0]);
        }

        ((IReloadableResourceManager) Minecraft.getMinecraft().getResourceManager()).registerReloadListener(loader);
    }

    /**
     * Whether {@code loader} may be called from more than one thread at a time.
     *
     * <p>The loaders the loader itself ships are audited for this: each of them reads a file, builds an object and
     * hands it over, and the state they keep - the set of domains they answer for - is filled before any model is
     * loaded. Every other loader belongs to a mod, and what a mod does in there is not ours to know, so those run one
     * at a time: they hold the same lock, but they do not hold each other's model loading up - unless they say they
     * are thread safe themselves, which a mod that knows its loader only reads can do.
     */
    static boolean isThreadSafe(ICustomModelLoader loader)
    {
        return loader instanceof IThreadSafeModelLoader
            || loader == B3DLoader.INSTANCE
            || loader == OBJLoader.INSTANCE
            || loader == ModelFluid.FluidLoader.INSTANCE
            || loader == ItemLayerModel.Loader.INSTANCE
            || loader == MultiLayerModel.Loader.INSTANCE
            || loader == ModelDynBucket.LoaderDynBucket.INSTANCE
            || loader == ModelLoader.VanillaLoader.INSTANCE
            || loader == ModelLoader.VariantLoader.INSTANCE;
    }

    /**
     * Asks the loaders whether they want a model.
     *
     * <p>The loaders that are known to be thread safe are asked without a lock, one after the other, and the others
     * are asked under one lock - all of them in one go, so that a location costs one lock and not one per loader.
     * With one lock per loader, eleven threads asking about six thousand locations spend more time handing the lock
     * over than the answers take.
     *
     * @return the loader that wants the model, or {@code null} when none of them does
     */
    private static ICustomModelLoader findLoader(ResourceLocation actual) throws LoaderException
    {
        loaderQuestions.incrementAndGet();
        Object known = loaderCache.get(actual);

        if (known != null)
        {
            return known == NO_LOADER ? null : (ICustomModelLoader) known;
        }

        ICustomModelLoader accepted = null;

        for (ICustomModelLoader loader : loaderSnapshot)
        {
            if (!isThreadSafe(loader))
            {
                continue;
            }

            if (accepts(loader, actual))
            {
                accepted = checkConflict(accepted, loader, actual);
            }
        }

        synchronized (unsafeLoaderLock)
        {
            for (ICustomModelLoader loader : loaderSnapshot)
            {
                if (isThreadSafe(loader))
                {
                    continue;
                }

                if (accepts(loader, actual))
                {
                    accepted = checkConflict(accepted, loader, actual);
                }
            }
        }

        loaderCache.put(actual, accepted == null ? NO_LOADER : accepted);
        return accepted;
    }

    /** How many times the loaders were asked which of them wants a location, and how many locations that was. */
    public static long loaderQuestions()
    {
        return loaderQuestions.get();
    }

    /** How many different locations the loaders were asked about. */
    public static int loaderLocations()
    {
        return loaderCache.size();
    }

    /** Asks one loader, saying which loader it was when it does not like the question. */
    private static boolean accepts(ICustomModelLoader loader, ResourceLocation actual) throws LoaderException
    {
        try
        {
            return loader.accepts(actual);
        }
        catch (Exception e)
        {
            throw new LoaderException(String.format("Exception checking if model %s can be loaded with loader %s, skipping", actual, loader), e);
        }
    }

    /** Whether two loaders want the same model, which is a setup mistake worth reporting. */
    private static ICustomModelLoader checkConflict(ICustomModelLoader accepted, ICustomModelLoader loader, ResourceLocation actual) throws LoaderException
    {
        if (accepted != null)
        {
            throw new LoaderException(String.format("2 loaders (%s and %s) want to load the same model %s", accepted, loader, actual));
        }

        return loader;
    }

    /** Loads a model, holding off the other loaders that are not known to be thread safe. */
    private static IModel loadModel(ICustomModelLoader loader, ResourceLocation location) throws Exception
    {
        if (isThreadSafe(loader))
        {
            return loader.loadModel(location);
        }

        synchronized (unsafeLoaderLock)
        {
            return loader.loadModel(location);
        }
    }

    /**
     * Runs {@code action} while every loader that is not known to be thread safe is held off.
     *
     * <p>Used for the work a mod's model does: a model that belongs to a mod is baked like the mod's loader is called,
     * one at a time.
     */
    static <T> T withUnsafeHeldOff(java.util.concurrent.Callable<T> action) throws Exception
    {
        synchronized (unsafeLoaderLock)
        {
            return action.call();
        }
    }

    public static boolean loaded(ResourceLocation location)
    {
        return cache.containsKey(location);
    }


    public static ResourceLocation getActualLocation(ResourceLocation location)
    {
        if(location instanceof ModelResourceLocation) return location;
        if(location.getPath().startsWith("builtin/")) return location;
        return new ResourceLocation(location.getNamespace(), "models/" + location.getPath());
    }

    /**
     * Primary method to get IModel instances.
     * ResourceLocation argument will be passed directly to the custom model loaders,
     * ModelResourceLocation argument will be loaded through the blockstate system.
     */
    public static IModel getModel(ResourceLocation location) throws Exception
    {
        IModel model;

        IModel cached = cache.get(location);
        if (cached != null) return cached;

        Deque<ResourceLocation> loading = loadingModels.get();

        for(ResourceLocation pending : loading)
        {
            if(location.getClass() == pending.getClass() && location.equals(pending))
            {
                throw new LoaderException("circular model dependencies, stack: [" + Joiner.on(", ").join(loading) + "]");
            }
        }
        loading.addLast(location);
        try
        {
            ResourceLocation aliased = aliases.get(location);
            if (aliased != null) return getModel(aliased);

            ResourceLocation actual = getActualLocation(location);
            ICustomModelLoader accepted = findLoader(actual);

            // no custom loaders found, try vanilla ones
            if(accepted == null)
            {
                if(VariantLoader.INSTANCE.accepts(actual))
                {
                     accepted = VariantLoader.INSTANCE;
                }
                else if(VanillaLoader.INSTANCE.accepts(actual))
                {
                    accepted = VanillaLoader.INSTANCE;
                }
            }

            if(accepted == null)
            {
                throw new LoaderException("no suitable loader found for the model " + location + ", skipping");
            }
            try
            {
                model = loadModel(accepted, actual);
            }
            catch(Exception e)
            {
                throw new LoaderException(String.format("Exception loading model %s with loader %s, skipping", location, accepted), e);
            }
            if(model == getMissingModel())
            {
                throw new LoaderException(String.format("Loader %s returned missing model while loading model %s", accepted, location));
            }
            if(model == null)
            {
                throw new LoaderException(String.format("Loader %s returned null while loading model %s", accepted, location));
            }
            textures.addAll(model.getTextures());
        }
        finally
        {
            ResourceLocation popLoc = loading.removeLast();
            if(popLoc != location)
            {
                throw new IllegalStateException("Corrupted loading model stack: " + popLoc + " != " + location);
            }
        }
        cache.put(location, model);
        for (ResourceLocation dep : model.getDependencies())
        {
            getModelOrMissing(dep);
        }
        return model;
    }

    /**
     * Use this if you don't care about the exception and want some model anyway.
     */
    public static IModel getModelOrMissing(ResourceLocation location)
    {
        try
        {
            return getModel(location);
        }
        catch(Exception e)
        {
            return getMissingModel(location, e);
        }
    }

    /**
     * Use this if you want the model, but need to log the error.
     */
    public static IModel getModelOrLogError(ResourceLocation location, String error)
    {
        try
        {
            return getModel(location);
        }
        catch(Exception e)
        {
            FMLLog.log.error(error, e);
            return getMissingModel(location, e);
        }
    }

    public static IModel getMissingModel()
    {
        final ModelLoader loader = VanillaLoader.INSTANCE.getLoader();
        if(loader == null)
        {
            throw new IllegalStateException("Using ModelLoaderRegistry too early.");
        }
        return loader.getMissingModel();
    }

    static IModel getMissingModel(ResourceLocation location, Throwable cause)
    {
        //IModel model =  new FancyMissingModel(ExceptionUtils.getStackTrace(cause).replaceAll("\\t", "    "));
        IModel model = new FancyMissingModel(getMissingModel(), location.toString());
        textures.addAll(model.getTextures());
        return model;
    }

    static void addAlias(ResourceLocation from, ResourceLocation to)
    {
        aliases.put(from, to);
    }

    public static void clearModelCache(IResourceManager manager)
    {
        ModelLoaderRegistry.manager = manager;
        aliases.clear();
        textures.clear();
        cache.clear();
        loaderCache.clear();
        loaderQuestions.set(0);
        // putting the builtin models in
        cache.put(new ResourceLocation("minecraft:builtin/generated"), ItemLayerModel.INSTANCE);
        cache.put(new ResourceLocation("minecraft:block/builtin/generated"), ItemLayerModel.INSTANCE);
        cache.put(new ResourceLocation("minecraft:item/builtin/generated"), ItemLayerModel.INSTANCE);
    }

    static Iterable<ResourceLocation> getTextures()
    {
        return textures;
    }

    public static class LoaderException extends Exception
    {
        public LoaderException(String message)
        {
            super(message);
        }

        public LoaderException(String message, Throwable cause)
        {
            super(message, cause);
        }

        private static final long serialVersionUID = 1L;
    }

    public static IAnimationStateMachine loadASM(ResourceLocation location, ImmutableMap<String, ITimeValue> customParameters)
    {
        return AnimationStateMachine.load(manager, location, customParameters);
    }
}
