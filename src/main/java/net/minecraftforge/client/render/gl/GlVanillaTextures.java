package net.minecraftforge.client.render.gl;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Dimensions;
import net.minecraftforge.client.render.api.SamplerDesc;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.TextureDesc;
import net.minecraftforge.client.render.api.TextureFormat;
import net.minecraftforge.client.resource.ResourceReloadVersion;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import java.io.IOException;
import java.nio.ByteBuffer;

/** Read-only views of images whose names, storage and sampling parameters remain Minecraft's. */
final class GlVanillaTextures {

    private final GlRenderApi api;

    GlVanillaTextures(GlRenderApi api) {
        this.api = api;
    }

    Texture acquire(ResourceLocation location) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.getTextureManager() == null) {
            throw new IllegalStateException("cannot import " + location + " before the texture manager is ready");
        }
        Borrow borrow = new Borrow(api, location, mc.getResourceManager(), mc.getTextureManager());
        borrow.resolve();
        return new Handle(borrow);
    }

    static final class Handle implements Texture {
        private volatile @Nullable Borrow borrow;

        private Handle(Borrow borrow) {
            this.borrow = borrow;
        }

        Handle snapshot(GlRenderApi api) {
            return new Handle(checkOwner(api));
        }

        /** Resolve before the draw changes vanilla's active unit or its bindings. */
        int prepare(GlRenderApi api) {
            Borrow borrow = checkOwner(api);
            Resolved image = borrow.resolve();
            if (image.desc.format() == TextureFormat.DEPTH32) {
                api.caps().require(CapabilityGroup.DEPTH_AS_TEXTURE, "sampling vanilla depth texture " + borrow.location);
            }
            return image.id;
        }

        private Borrow checkOwner(GlRenderApi api) {
            Borrow borrow = ensureOpen();
            if (borrow.api != api) {
                throw new IllegalArgumentException("the vanilla texture must come from this GL render API");
            }
            return borrow;
        }

        private Borrow ensureOpen() {
            Borrow borrow = this.borrow;
            if (borrow == null) throw new IllegalStateException("the vanilla texture handle is closed");
            borrow.api.ensureOpen();
            return borrow;
        }

        @Override
        public TextureDesc desc() {
            Borrow borrow = ensureOpen();
            return (borrow.api.isRenderThread() ? borrow.resolve() : borrow.last).desc;
        }

        @Override
        public void upload(ByteBuffer pixels, int level) {
            ensureOpen();
            throw new UnsupportedOperationException("imported vanilla textures are read-only");
        }

        @Override
        public void uploadRegion(ByteBuffer pixels, int level, int x, int y, int width, int height) {
            ensureOpen();
            throw new UnsupportedOperationException("imported vanilla textures are read-only");
        }

        @Override
        public void close() {
            borrow = null;
        }
    }

    private record Resolved(ITextureObject texture, int id, long version, TextureDesc desc) {}

    /** Shared only between a handle and its submitted draws; never registered with the resource manager. */
    private static final class Borrow {
        final GlRenderApi api;
        final ResourceLocation location;
        final @Nullable IResourceManager resources;
        final TextureManager manager;
        final ResourceReloadVersion reload;
        volatile Resolved last;

        Borrow(GlRenderApi api, ResourceLocation location, @Nullable IResourceManager resources, TextureManager manager) {
            this.api = api;
            this.location = location;
            this.resources = resources;
            this.manager = manager;
            this.reload = ResourceReloadVersion.track(resources);
        }

        Resolved resolve() {
            ITextureObject texture = manager.getTexture(location);
            long version = reload.version();
            Resolved previous = last;
            // These exact vanilla classes inherit AbstractTexture's non-binding ID getter. Other implementations
            // (including downloaded skins) may upload from getGlTextureId itself, so protect their bindings below.
            if (previous != null && texture == previous.texture && previous.version == version
                    && (texture.getClass() == TextureMap.class || texture.getClass() == SimpleTexture.class
                    || texture.getClass() == DynamicTexture.class) && texture.getGlTextureId() == previous.id) {
                return previous;
            }

            return GlStateManager.withTexture2DState(() -> resolveOnScratchUnit(texture, version));
        }

        private Resolved resolveOnScratchUnit(@Nullable ITextureObject texture, long version) {
            if (texture == null) {
                if (location.equals(TextureMap.LOCATION_BLOCKS_TEXTURE) || location.getPath().endsWith("atlas.png")) {
                    throw new IllegalArgumentException("the vanilla texture " + location + " is an atlas Minecraft has"
                            + " not stitched yet; import it once the atlas exists");
                }
                if (!resourceExists(resources, location)) {
                    throw new IllegalArgumentException("there is no resource at " + location
                            + ", so there is no vanilla texture to import");
                }
                texture = new SimpleTexture(location);
                load(texture);
            }
            // If the manager already maps the location to its missing-image fallback, that is its image too.
            int id = texture.getGlTextureId();
            if (id == 0) {
                load(texture);
                id = texture.getGlTextureId();
                if (id == 0) throw new IllegalArgumentException("the vanilla texture has no GL id: " + location);
            }
            Resolved previous = last;
            if (previous != null && texture == previous.texture && id == previous.id && version == previous.version) {
                return previous;
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            return last = new Resolved(texture, id, version, describeBoundTexture(id));
        }

        private void load(ITextureObject texture) {
            if (!manager.loadTexture(location, texture)) {
                throw new IllegalArgumentException("could not load the vanilla texture: " + location);
            }
        }
    }

    private static boolean resourceExists(@Nullable IResourceManager manager, ResourceLocation location) {
        if (manager == null) {
            return false;
        }
        try (IResource resource = manager.getResource(location)) {
            return resource != null;
        } catch (IOException missing) {
            return false;
        }
    }

    private static TextureDesc describeBoundTexture(int id) {
        int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0) {
            throw new IllegalStateException("the vanilla texture has no level-zero image: " + id);
        }
        int internal = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        return new TextureDesc(width, height, 1, 1, Dimensions.D2, importedFormat(internal), true,
                importedSampler(width, height));
    }

    private static TextureFormat importedFormat(int internal) {
        return switch (internal) {
            case GL21.GL_SRGB8_ALPHA8 -> TextureFormat.RGBA8_SRGB;
            case GL30.GL_R8 -> TextureFormat.R8_UNORM;
            case GL30.GL_RGBA16F -> TextureFormat.RGBA16_SFLOAT;
            case GL14.GL_DEPTH_COMPONENT32, GL14.GL_DEPTH_COMPONENT24, GL11.GL_DEPTH_COMPONENT ->
                    TextureFormat.DEPTH32;
            default -> TextureFormat.RGBA8_UNORM;
        };
    }

    private static SamplerDesc importedSampler(int width, int height) {
        int min = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER);
        int mag = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER);
        int wrapS = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S);
        int wrapT = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T);
        SamplerDesc.Filter minFilter = switch (min) {
            case GL11.GL_NEAREST, GL11.GL_NEAREST_MIPMAP_NEAREST, GL11.GL_NEAREST_MIPMAP_LINEAR ->
                    SamplerDesc.Filter.NEAREST;
            default -> SamplerDesc.Filter.LINEAR;
        };
        SamplerDesc.Filter magFilter = mag == GL11.GL_NEAREST
                ? SamplerDesc.Filter.NEAREST : SamplerDesc.Filter.LINEAR;
        SamplerDesc.MipRange mips = switch (min) {
            case GL11.GL_NEAREST_MIPMAP_NEAREST, GL11.GL_LINEAR_MIPMAP_NEAREST,
                    GL11.GL_NEAREST_MIPMAP_LINEAR, GL11.GL_LINEAR_MIPMAP_LINEAR -> {
                int physicalMax = GlTextureUploads.physicalMaxLevel(width, height);
                int base = Math.max(0, Math.min(physicalMax,
                        GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL)));
                int max = Math.max(base, Math.min(physicalMax,
                        GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL)));
                yield new SamplerDesc.MipRange(base, max);
            }
            default -> null;
        };
        return new SamplerDesc(minFilter, magFilter, importedWrap(wrapS), importedWrap(wrapT), mips);
    }

    private static SamplerDesc.Wrap importedWrap(int wrap) {
        return switch (wrap) {
            case GL11.GL_REPEAT -> SamplerDesc.Wrap.REPEAT;
            case GL14.GL_MIRRORED_REPEAT -> SamplerDesc.Wrap.MIRRORED_REPEAT;
            default -> SamplerDesc.Wrap.CLAMP;
        };
    }
}
