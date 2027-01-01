package net.minecraftforge.client.render.registry;

import net.minecraftforge.client.render.api.Camera;
import net.minecraftforge.client.render.api.FrameView;
import net.minecraftforge.client.render.api.Rect;
import org.joml.Matrix4f;

final class RegistryViews {
    private RegistryViews() {}

    static FrameView frameWithCamera() {
        float[] identity = new Matrix4f().get(new float[16]);
        Camera first = new Camera(identity, identity, identity, identity, 0, 0, 0, 0, 0, 0);
        return new FrameView(1, 0, 0, 0.5F, new Rect(0, 0, 800, 600), first, null);
    }

    // A different invocation in the same frame: translated view, scaled clip coordinates, nonzero origin.
    static RenderView worldView() {
        Matrix4f view = new Matrix4f().translation(10, 20, 30);
        Matrix4f clip = new Matrix4f().scaling(2).setTranslation(1, 2, 3);
        return RenderView.world(new Camera(view.get(new float[16]),
                new Matrix4f(clip).mul(new Matrix4f(view).invert()).get(new float[16]),
                clip.get(new float[16]), new Matrix4f(clip).invert().get(new float[16]),
                20, 30, 40, 10, 10, 10));
    }
}
