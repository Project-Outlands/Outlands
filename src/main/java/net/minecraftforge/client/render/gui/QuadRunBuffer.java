package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.gui.core.QuadBatch;

import java.util.ArrayList;
import java.util.List;

/**
 * Quads grouped into ordered runs of one image each, so drawing keeps the order they were pushed in while every run
 * is still a single mesh and a single draw.
 */
final class QuadRunBuffer {
    private final List<Group> groups = new ArrayList<>();
    private int quadCount;

    void quad(GuiImage image, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
              float u0, float v0, float u1, float v1, int argb) {
        Group group = groups.isEmpty() ? null : groups.get(groups.size() - 1);
        if (group == null || group.image != image) {
            group = new Group(image);
            groups.add(group);
        }
        group.batch.addQuad(x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1, argb);
        quadCount++;
    }

    void rect(GuiImage image, float x, float y, float width, float height,
              float u0, float v0, float u1, float v1, int argb) {
        if (width < 0.0f || height < 0.0f) {
            throw new IllegalArgumentException("Rectangle dimensions must be non-negative");
        }
        quad(image, x, y, x + width, y, x + width, y + height, x, y + height, u0, v0, u1, v1, argb);
    }

    void clear() {
        groups.clear();
        quadCount = 0;
    }

    int quadCount() {
        return quadCount;
    }

    boolean isEmpty() {
        return quadCount == 0;
    }

    int groupCount() {
        return groups.size();
    }

    Group group(int index) {
        return groups.get(index);
    }

    /** One run: an image and the quads pushed for it before the next image change. */
    static final class Group {
        final GuiImage image;
        final QuadBatch batch = new QuadBatch(16);

        Group(GuiImage image) {
            this.image = image;
        }
    }
}
