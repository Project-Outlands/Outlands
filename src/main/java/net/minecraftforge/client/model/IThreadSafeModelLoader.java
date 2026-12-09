package net.minecraftforge.client.model;

/**
 * A model loader that may be asked about a model, and asked to load one, while another thread is doing the same.
 *
 * <p>Every registered loader is asked whether it wants each model location, and the ones that do not say otherwise
 * are asked one at a time: what a mod does in there is not the loader's to know, and a loader that keeps a plain map
 * of what it has seen would be corrupted by two threads at once. A loader that only reads state which was filled
 * before the first model was asked for - a set of locations, a resource manager - can say so here, and is then
 * asked without a lock.
 *
 * @see ModelLoaderRegistry
 */
public interface IThreadSafeModelLoader
{
}
