package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.gui.core.GuiProjection;
import net.minecraftforge.client.render.gui.core.QuadBatch;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * One logical draw scope: one pass, one reusable dynamic mesh and one canvas.
 *
 * <p>A GUI scope draws logical pixels with y growing downwards into the frame's own attachments. A world scope
 * draws with the caller's MVP instead, and a picture-in-picture scope draws the GUI projection into a named pass;
 * all three hand out the same canvas, and what differs is the projection, the pass and the depth it starts with.</p>
 */
public final class GuiFrame implements AutoCloseable, GuiScope {
    private static final int INITIAL_QUAD_CAPACITY = 256;

    private final GuiLayer layer;
    private final int guiWidth;
    private final int guiHeight;
    private final boolean world;
    private final Pass pass;
    private final Mesh mesh;
    private final GuiCanvas canvas;
    private boolean closed;

    /** A GUI scope that draws where it is called. */
    GuiFrame(GuiLayer layer, int guiWidth, int guiHeight) {
        this(layer, guiWidth, guiHeight, false, PassDesc.current(), guiProjection(guiWidth, guiHeight), Depth.OFF);
    }

    /** A GUI scope that draws into a named pass, for picture-in-picture. */
    GuiFrame(GuiLayer layer, int guiWidth, int guiHeight, PassDesc passDesc) {
        this(layer, guiWidth, guiHeight, false, passDesc, guiProjection(guiWidth, guiHeight), Depth.OFF);
    }

    /** A world scope: the caller's MVP, a depth mode, and the stage the pass is anchored at. */
    GuiFrame(GuiLayer layer, Matrix4fc viewProjection, Depth depth, @Nullable String anchor) {
        this(layer, 0, 0, true, anchor == null ? PassDesc.current() : PassDesc.current().at(anchor),
                viewProjection.get(new float[GuiProjection.MATRIX_SIZE]), depth);
    }

    private GuiFrame(GuiLayer layer, int guiWidth, int guiHeight, boolean world, PassDesc passDesc,
                     float[] projection, Depth depth) {
        this.layer = layer;
        this.guiWidth = guiWidth;
        this.guiHeight = guiHeight;
        this.world = world;
        this.pass = layer.api().pass(passDesc);
        try {
            this.mesh = layer.api().mesh(layer.meshDesc());
            try {
                this.canvas = new GuiCanvas(layer, this, new QuadBatch(INITIAL_QUAD_CAPACITY), projection);
                if (!Depth.OFF.equals(depth)) canvas.setDepth(depth);
            } catch (RuntimeException | Error failure) {
                mesh.close();
                throw failure;
            }
        } catch (RuntimeException | Error failure) {
            pass.close(); // opening a named pass may already have switched the framebuffer
            throw failure;
        }
    }

    private static float[] guiProjection(int guiWidth, int guiHeight) {
        float[] projection = new float[GuiProjection.MATRIX_SIZE];
        GuiProjection.set(guiWidth, guiHeight, projection, 0);
        return projection;
    }

    public GuiCanvas canvas() {
        return canvas;
    }

    /** The logical width, or zero in a world scope. */
    public int guiWidth() {
        return guiWidth;
    }

    /** The logical height, or zero in a world scope. */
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

    @Override
    public Pass pass() {
        return pass;
    }

    @Override
    public Mesh mesh() {
        return mesh;
    }

    @Override
    public boolean world() {
        return world;
    }

    GuiLayer layer() {
        return layer;
    }
}
