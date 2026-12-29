package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.gui.core.GuiProjection;
import net.minecraftforge.client.render.gui.core.QuadBatch;

/** One logical GUI draw scope: one pass, one reusable dynamic mesh and one canvas. */
public final class GuiFrame implements AutoCloseable {
    private static final int INITIAL_QUAD_CAPACITY = 256;

    private final GuiLayer layer;
    private final int guiWidth;
    private final int guiHeight;
    private final Pass pass;
    private final Mesh mesh;
    private final float[] projection = new float[GuiProjection.MATRIX_SIZE];
    private final GuiCanvas canvas;
    private boolean closed;

    GuiFrame(GuiLayer layer, int guiWidth, int guiHeight) {
        this.layer = layer;
        this.guiWidth = guiWidth;
        this.guiHeight = guiHeight;
        this.pass = layer.api().pass(PassDesc.current());
        this.mesh = layer.api().mesh(layer.meshDesc());
        GuiProjection.set(guiWidth, guiHeight, projection, 0);
        this.canvas = new GuiCanvas(layer, this, new QuadBatch(INITIAL_QUAD_CAPACITY), projection);
    }

    public GuiCanvas canvas() {
        return canvas;
    }

    public int guiWidth() {
        return guiWidth;
    }

    public int guiHeight() {
        return guiHeight;
    }

    public void flush() {
        canvas.flush();
    }

    public int quads() {
        return canvas.quads();
    }

    public int flushes() {
        return canvas.flushes();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            canvas.close();
        } finally {
            try {
                mesh.close();
            } finally {
                pass.close();
            }
        }
    }

    Pass pass() {
        return pass;
    }

    Mesh mesh() {
        return mesh;
    }

    GuiLayer layer() {
        return layer;
    }
}
