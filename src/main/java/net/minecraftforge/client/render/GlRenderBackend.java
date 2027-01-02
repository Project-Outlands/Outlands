package net.minecraftforge.client.render;

import net.minecraft.client.Minecraft;
import net.minecraftforge.client.render.api.RenderApis;
import net.minecraftforge.client.render.gl.GlLegacyTransformView;
import net.minecraftforge.client.render.gl.GlRenderApi;
import net.minecraftforge.client.render.gui.GuiLayer;
import net.minecraftforge.client.render.state.LegacyTransformView;
import net.minecraftforge.client.render.state.RenderState;
import net.minecraftforge.client.render.vertex.FrameViews;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.Display;
import org.lwjgl.sdl.SDLVideo;

/** The vanilla OpenGL backend, including its implementation of the portable render API. */
public final class GlRenderBackend implements RenderBackend {

    private static final Logger LOGGER = LogManager.getLogger("RenderApi/GL");
    /** One instance: the view reads the matrix stack and holds nothing else, and installing another would be refused. */
    private static final LegacyTransformView LEGACY_TRANSFORM = new GlLegacyTransformView();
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
        try {
            api = new GlRenderApi();
        } catch (UnsupportedOperationException unsupported) {
            // The context belongs to vanilla. Missing features disable only the optional API, not the window.
            LOGGER.warn("GL render API unavailable; keeping vanilla rendering: {}", unsupported.getMessage());
            return;
        }
        FrameViews.partialTicksFrom(() -> {
            Minecraft client = Minecraft.getMinecraft();
            return client == null ? 0.0F : client.getFramePartialTicks();
        });
        RenderApis.install(api);
        // Hooks that run inside a legacy renderer - entity layers, held items, the first-person arm - read the
        // transform they are in from here.
        RenderState.installLegacyTransform(LEGACY_TRANSFORM);
    }

    @Override
    public void beforePresent() {
        if (api != null) {
            api.beforePresent();
        }
    }

    @Override
    public void present() {
        if (api != null) {
            api.onDisplaySwap();
        }
    }

    @Override
    public void close() {
        if (api == null) {
            return;
        }
        try {
            GuiLayer.closeShared(api);
        } finally {
            RenderApis.uninstall();
            RenderState.clearLegacyTransform();
            api.close();
            api = null;
        }
    }
}
