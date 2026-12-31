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

package net.minecraftforge.fml.relauncher;

import net.minecraft.launchwrapper.Launch;

import java.util.Map;

public class FMLCorePlugin implements IFMLLoadingPlugin
{
    static
    {
        // Harmonia's legacy bridge and codecs reference paulscode.sound.* types. Keep the whole
        // Harmonia tree in the LaunchClassLoader so those interfaces have a single class identity.
        top.outlands.foundation.boot.ActualClassLoader.classLoaderInclusions.add("top.outlands.harmonia.");
        // That loader also runs every coremod transformer over what it loads. Harmonia is an engine library,
        // not a mod: nothing in it is meant to be rewritten, and its Java 25 class files are more than an
        // older transformer may be able to read, so it joins org.lwjgl and the mixin packages in the
        // transformer exclusions. Only transformers registered for one of its class names still run.
        top.outlands.foundation.boot.ActualClassLoader.transformerExceptions.add("top.outlands.harmonia.");
    }

    @Override
    public String[] getASMTransformerClass()
    {
        return new String[] {
                             "net.minecraftforge.fml.common.asm.transformers.SideTransformer",
                             // Rewrites LWJGL2 call sites of mods to native LWJGL3 calls (never modifies org.lwjgl.**).
                             "net.minecraftforge.lwjgl.legacy.Lwjgl2CompatTransformer",
                            };
    }

    @Override
    public String getAccessTransformerClass()
    {
        return "net.minecraftforge.fml.common.asm.transformers.AccessTransformer";
    }
    @Override
    public String getModContainerClass()
    {
        return "net.minecraftforge.fml.common.FMLContainer";
    }

    @Override
    public String getSetupClass()
    {
        return "net.minecraftforge.fml.common.asm.FMLSanityChecker";
    }
}
