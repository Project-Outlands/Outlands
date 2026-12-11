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

package net.minecraftforge.fml.common.asm;

import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.Launch;

/**
 * Wraps a class transformer a coremod named through {@code getASMTransformerClass()}, so that a failure inside it says
 * which coremod it came from.
 *
 * <p>It used to be a class generated per transformer and served from an in-memory {@code asmgen:} class path entry.
 * Launchwrapper's registration takes a class name and instantiates it through the class loader itself, and the two
 * constants a wrapper needs - the transformer and the coremod - had to travel through that name. The class loader
 * takes transformer instances as well, so the wrapper is an ordinary object now and nothing is generated or added to
 * the class path.
 */
public final class ASMTransformerWrapper
{
    private ASMTransformerWrapper() {}

    public static class TransformerWrapper implements IClassTransformer
    {
        private final String parentClass;
        private final String coreMod;
        private final IClassTransformer parent;

        /**
         * @param parentClass the transformer the coremod named; loaded and instantiated right here, the way
         *                    registering it by name did
         * @param coreMod the coremod that named it, which is what a failure is blamed on
         */
        public TransformerWrapper(String parentClass, String coreMod)
        {
            this.parentClass = parentClass;
            this.coreMod = coreMod;
            try
            {
                this.parent = (IClassTransformer) Launch.classLoader.loadClass(parentClass).getConstructor().newInstance();
            }
            catch (Exception e)
            {
                throw new RuntimeException(e);
            }
        }

        @Override
        public byte[] transform(String name, String transformedName, byte[] basicClass)
        {
            try
            {
                return parent.transform(name, transformedName, basicClass);
            }
            catch(Throwable e)
            {
                throw new TransformerException("Exception in class transformer " + parent + " from coremod " + coreMod, e);
            }
        }

        @Override
        public String toString()
        {
            return "TransformerWrapper(" + parentClass + ", " + coreMod + ")";
        }

        @Override
        public int getPriority() {
            return parent.getPriority();
        }
    }

    static class TransformerException extends RuntimeException
    {
        private static final long serialVersionUID = -6616232415696157218L;

        public TransformerException(String message, Throwable cause)
        {
            super(message, cause);
        }
    }
}
