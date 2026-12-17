package net.minecraftforge.client.render;

import net.minecraft.client.Minecraft;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.gl.GlRenderApi;
import net.minecraftforge.client.render.vertex.FrameViews;
import org.lwjgl.opengl.Display;
import org.lwjgl.sdl.SDLVideo;

/** The vanilla OpenGL backend, including its implementation of the portable render API. */
public final class GlRenderBackend implements RenderBackend {

    private GlRenderApi api;

    @Override
    public String id() {
        return RenderBackends.VANILLA_GL_ID;
    }

    @Override
    public long sdlWindowFlags() {
        return SDLVideo.SDL_WINDOW_OPENGL;
    }

    @Override
    public boolean isOpenGl() {
        return true;
    }

    @Override
    public void init(long window) {
        if (api != null || !Display.hasGLContext()) {
            return;
        }
        api = new GlRenderApi();
        FrameViews.partialTicksFrom(() -> Minecraft.getMinecraft().getRenderPartialTicks());
        RenderApis.install(api);
    }

    @Override
    public void present() {
        if (api != null) {
            api.endFrame();
        }
    }

    @Override
    public void close() {
        if (api == null) {
            return;
        }
        RenderApis.uninstall();
        api.close();
        api = null;
    }
}
