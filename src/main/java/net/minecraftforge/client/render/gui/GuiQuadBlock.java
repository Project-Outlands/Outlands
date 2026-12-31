package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Mesh;

import java.util.ArrayList;
import java.util.List;

/**
 * A retained list of textured quads that only rebuilds its meshes when its content changed.
 *
 * <p>Callers push quads when their content changes and draw the block every frame; a terminal, a Markdown document
 * and a mod's own bitmap font all use the same block. Quads keep the order they were pushed in: consecutive quads
 * with the same image form one run, and every run is one mesh and one draw.</p>
 *
 * <p>The block belongs to whoever created it through {@link GuiLayer#quadBlock()} and has to be closed. It is not
 * tied to a frame, so it outlives the screen that filled it.</p>
 */
public final class GuiQuadBlock implements AutoCloseable {
    private final GuiLayer layer;
    private final QuadRunBuffer buffer = new QuadRunBuffer();
    private final List<Mesh> meshes = new ArrayList<>();
    private int revision = 1;
    private int builtRevision;
    private boolean closed;

    GuiQuadBlock(GuiLayer layer) {
        this.layer = layer;
        layer.counters().openBlocks++;
    }

    /** Drops every quad. The meshes are rebuilt on the next draw. */
    public void clear() {
        ensureOpen();
        buffer.clear();
        revision++;
    }

    /** Marks the content stale without dropping it, for images whose pixels or size changed. */
    public void invalidate() {
        ensureOpen();
        revision++;
    }

    /** Adds one quad, corners top-left, top-right, bottom-right, bottom-left, as {@code QuadBatch} writes them. */
    public void quad(GuiImage image, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                     float u0, float v0, float u1, float v1, int argb) {
        ensureOpen();
        if (image == null) throw new NullPointerException("image");
        buffer.quad(image, x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1, argb);
        revision++;
    }

    /** Adds one axis-aligned rectangle whose UVs run from the image's top-left corner to its bottom-right one. */
    public void rect(GuiImage image, float x, float y, float width, float height,
                     float u0, float v0, float u1, float v1, int argb) {
        ensureOpen();
        if (image == null) throw new NullPointerException("image");
        buffer.rect(image, x, y, width, height, u0, v0, u1, v1, argb);
        revision++;
    }

    /** The content revision: it moves whenever a quad was added, dropped or invalidated. */
    public int revision() {
        ensureOpen();
        return revision;
    }

    public int quadCount() {
        ensureOpen();
        return buffer.quadCount();
    }

    public boolean isEmpty() {
        ensureOpen();
        return buffer.isEmpty();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (Mesh mesh : meshes) mesh.close();
        meshes.clear();
        buffer.clear();
        layer.counters().openBlocks--;
    }

    int groupCount() {
        ensureOpen();
        return buffer.groupCount();
    }

    GuiImage image(int group) {
        ensureOpen();
        return buffer.group(group).image;
    }

    Mesh mesh(int group) {
        ensureOpen();
        if (builtRevision != revision) rebuild();
        return meshes.get(group);
    }

    private void rebuild() {
        int groups = buffer.groupCount();
        for (int index = 0; index < groups; index++) {
            QuadRunBuffer.Group group = buffer.group(index);
            Mesh mesh;
            if (index < meshes.size()) {
                mesh = meshes.get(index);
            } else {
                mesh = layer.api().mesh(layer.meshDesc());
                meshes.add(mesh);
            }
            mesh.upload(group.batch.data(), null);
        }
        while (meshes.size() > groups) {
            meshes.remove(meshes.size() - 1).close();
        }
        builtRevision = revision;
        GuiCounters counters = layer.counters();
        counters.blockBuilds++;
        counters.blockQuads += buffer.quadCount();
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("GuiQuadBlock is closed");
    }
}
