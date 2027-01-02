package net.minecraftforge.client.render.gui;

import net.minecraft.item.ItemStack;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DepthBias;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.Uniforms;
import net.minecraftforge.client.render.gui.core.FlushPolicy;
import net.minecraftforge.client.render.gui.core.GuiClip;
import net.minecraftforge.client.render.gui.core.GuiColor;
import net.minecraftforge.client.render.gui.core.GuiScale;
import net.minecraftforge.client.render.gui.core.GuiTransform;
import net.minecraftforge.client.render.gui.core.QuadBatch;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/** Immediate-mode 2D canvas with CPU-transformed vertices and delayed batching. */
public final class GuiCanvas {
    private static final int MAX_QUADS_PER_FLUSH = 4096;
    private static final float[] IDENTITY = identityMatrix();

    private final GuiLayer layer;
    private final GuiScope scope;
    private final RenderApi api;
    private final QuadBatch batch;
    private final GuiTransform transform = new GuiTransform();
    private final GuiClip clip = new GuiClip();
    private final FlushPolicy flushPolicy = new FlushPolicy();
    private final Matrix4f projection;
    private final Matrix4f viewProjection = new Matrix4f();
    private final Matrix4f model = new Matrix4f();
    private final float[] modelMatrix = new float[16];

    private GuiImage image;
    private int color = GuiColor.WHITE;
    private int tint = GuiColor.WHITE;
    private float alpha = 1.0f;
    private Blend blend = Blend.ALPHA; // what the next flush uses: the caller's choice, or what the image asks for
    private @Nullable Blend chosen;
    private Depth depth = Depth.OFF;
    private DepthBias bias;
    private int totalQuads;
    private int flushes;
    private boolean closed;

    GuiCanvas(GuiLayer layer, GuiScope scope, QuadBatch batch, float[] projection) {
        this.layer = layer;
        this.scope = scope;
        this.api = layer.api();
        this.batch = batch;
        this.projection = new Matrix4f().set(projection);
        this.viewProjection.set(this.projection);
        this.image = layer.white();
    }

    public void save() {
        ensureOpen();
        transform.push();
    }

    public void restore() {
        ensureOpen();
        transform.pop();
    }

    public void translate(float x, float y) {
        ensureOpen();
        transform.translate(x, y);
    }

    public void scale(float x, float y) {
        ensureOpen();
        transform.scale(x, y);
    }

    /**
     * A read-only snapshot of the current canvas transform, for callers that have to mirror it into another drawing
     * API - a compatibility path that still draws through GL, for example. It does not change with later canvas
     * calls, and the canvas keeps owning the transform.
     */
    public GuiTransform.Snapshot transform() {
        return transform.snapshot();
    }

    public void pushClip(float x, float y, float width, float height) {
        ensureOpen();
        requireGuiScope("a clip stack");
        flush();
        clip.push(x, y, width, height);
    }

    public void popClip() {
        ensureOpen();
        requireGuiScope("a clip stack");
        flush();
        clip.pop();
    }

    /** The vertex color of every following primitive, as ARGB; see {@link GuiColor} for the byte layout. */
    public void setColor(int argb) {
        ensureOpen();
        color = argb;
    }

    /**
     * The tint multiplied into every following primitive. Only the RGB bytes are used: the alpha byte is ignored,
     * because whole-canvas transparency is {@link #setAlpha(float)} and per-primitive transparency is
     * {@link #setColor(int)}.
     */
    public void setTint(int argb) {
        ensureOpen();
        if (tint == argb) return;
        flush();
        tint = argb;
    }

    public void setAlpha(float value) {
        ensureOpen();
        if (!Float.isFinite(value) || value < 0.0f) throw new IllegalArgumentException("alpha must be finite and non-negative");
        if (alpha == value) return;
        flush();
        alpha = value;
    }

    /**
     * The blend every following primitive uses, whatever image it draws. Without a call to this the canvas follows
     * the image: a straight picture blends with {@link Blend#ALPHA} and a premultiplied one with
     * {@link Blend#PREMULTIPLIED}. A call here overrides that for every image; {@code null} hands the choice back
     * to the images.
     */
    public void setBlend(@Nullable Blend mode) {
        ensureOpen();
        if (chosen == mode) return;
        Blend next = blendFor(mode, image);
        flushBeforeStateChange(stateKey(next, depth, image));
        chosen = mode;
        blend = next;
    }

    private static Blend blendFor(@Nullable Blend chosen, GuiImage image) {
        return chosen != null ? chosen : image.premultiplied() ? Blend.PREMULTIPLIED : Blend.ALPHA;
    }

    public void setDepth(Depth mode) {
        ensureOpen();
        if (mode == null) throw new NullPointerException("mode");
        if (depth.equals(mode)) return;
        flushBeforeStateChange(stateKey(blend, mode, image));
        depth = mode;
    }

    /**
     * The depth bias every following draw applies, or {@code null} for none. A world-space canvas uses it to keep a
     * label or a screen from z-fighting with the surface it lies on.
     */
    public void setDepthBias(DepthBias value) {
        ensureOpen();
        if (bias == value) return;
        flush();
        bias = value;
    }

    public void setZ(float value) {
        ensureOpen();
        if (!Float.isFinite(value)) throw new IllegalArgumentException("z must be finite");
        batch.setZ(value);
    }

    public void fillRect(float x, float y, float width, float height) {
        ensureOpen();
        GuiImage previous = image;
        setImage(layer.white());
        addRect(x, y, width, height, 0.0f, 0.0f, 1.0f, 1.0f);
        setImage(previous);
    }

    public void gradientRect(float x, float y, float width, float height,
                             int colorTopLeft, int colorTopRight, int colorBottomRight, int colorBottomLeft) {
        ensureOpen();
        GuiImage previous = image;
        setImage(layer.white());
        addGradientRect(x, y, width, height, colorTopLeft, colorTopRight, colorBottomRight, colorBottomLeft);
        setImage(previous);
    }

    public void quad(GuiImage texture, float x, float y, float width, float height,
                     float u0, float v0, float u1, float v1) {
        ensureOpen();
        if (texture == null) throw new NullPointerException("texture");
        setImage(texture);
        addQuad(x, y, x + width, y, x + width, y + height, x, y + height, u0, v0, u1, v1);
    }

    public void ninePatch(GuiImage texture, GuiImage.Insets insets, float x, float y, float width, float height) {
        ensureOpen();
        if (texture == null) throw new NullPointerException("texture");
        if (insets == null) throw new NullPointerException("insets");
        if (width < 0.0f || height < 0.0f) throw new IllegalArgumentException("Nine-patch dimensions must be non-negative");
        if (insets.left() + insets.right() > texture.width() || insets.top() + insets.bottom() > texture.height()) {
            throw new IllegalArgumentException("Nine-patch insets exceed the image size");
        }
        if (width < insets.left() + insets.right() || height < insets.top() + insets.bottom()) {
            throw new IllegalArgumentException("Nine-patch destination is smaller than its fixed insets");
        }

        setImage(texture);
        float u1 = insets.left() / (float) texture.width();
        float v1 = insets.top() / (float) texture.height();
        float u2 = (texture.width() - insets.right()) / (float) texture.width();
        float v2 = (texture.height() - insets.bottom()) / (float) texture.height();
        float right = x + width;
        float bottom = y + height;
        float middleX = x + insets.left();
        float middleY = y + insets.top();
        float middleRight = right - insets.right();
        float middleBottom = bottom - insets.bottom();

        addRect(x, y, insets.left(), insets.top(), 0.0f, 0.0f, u1, v1);
        addRect(middleX, y, middleRight - middleX, insets.top(), u1, 0.0f, u2, v1);
        addRect(middleRight, y, insets.right(), insets.top(), u2, 0.0f, 1.0f, v1);
        addRect(x, middleY, insets.left(), middleBottom - middleY, 0.0f, v1, u1, v2);
        addRect(middleX, middleY, middleRight - middleX, middleBottom - middleY, u1, v1, u2, v2);
        addRect(middleRight, middleY, insets.right(), middleBottom - middleY, u2, v1, 1.0f, v2);
        addRect(x, middleBottom, insets.left(), insets.bottom(), 0.0f, v2, u1, 1.0f);
        addRect(middleX, middleBottom, middleRight - middleX, insets.bottom(), u1, v2, u2, 1.0f);
        addRect(middleRight, middleBottom, insets.right(), insets.bottom(), u2, v2, 1.0f, 1.0f);
    }

    /** Draws an already uploaded mesh in the current canvas transform. Used by retained GUI content. */
    public void drawMesh(Mesh mesh, GuiImage texture) {
        ensureOpen();
        if (mesh == null) throw new NullPointerException("mesh");
        if (texture == null) throw new NullPointerException("texture");
        flush();
        Rect scissor = currentScissor();
        if (empty(scissor)) return;

        // The GUI program computes uViewProj * uModel * position, so the canvas transform must live in uModel
        // only. Folding it into uViewProj as well would apply it twice.
        transform.writeMatrix(modelMatrix, 0);
        model.set(modelMatrix);
        viewProjection.set(projection);
        Uniforms uniforms = api.uniforms()
                .mat4("uViewProj", viewProjection)
                .mat4("uModel", model)
                .vec3("uTint", GuiColor.red(tint) / 255.0f, GuiColor.green(tint) / 255.0f, GuiColor.blue(tint) / 255.0f)
                .f32("uAlpha", alpha)
                .i32("uPremultiplied", texture.premultiplied() ? 1 : 0)
                .texture("image", texture.texture(), null);
        api.draw(scope.pass(), withBias(new DrawCall(layer.program(), uniforms, mesh, blendFor(chosen, texture), depth,
                Cull.NONE, 1, scissor != null, scissor)));
        flushes++;
    }

    /** Draws an already uploaded mesh backed by a raw API texture. */
    public void drawMesh(Mesh mesh, Texture texture) {
        if (texture == null) throw new NullPointerException("texture");
        drawMesh(mesh, GuiImage.borrowed(texture));
    }

    /**
     * Draws vanilla-font text with its top-left corner at {@code (x, y)}, in the current transform and state.
     * Requires {@code VANILLA_TEXTURES}; see {@link GuiLayer#text()}.
     */
    public void text(String text, float x, float y, int argb, boolean shadow) {
        ensureOpen();
        layer.text().draw(this, text, x, y, argb, shadow);
    }

    /** The width of {@code text} in the current font, in logical pixels. */
    public float textWidth(String text) {
        ensureOpen();
        return layer.text().width(text);
    }

    /**
     * Draws a retained quad block at {@code (x, y)}, one draw per run, with the current state. The block is not
     * rebuilt unless its content changed.
     */
    public void draw(GuiQuadBlock block, float x, float y) {
        ensureOpen();
        if (block == null) throw new NullPointerException("block");
        if (block.isEmpty()) return;
        save();
        translate(x, y);
        int groups = block.groupCount();
        for (int group = 0; group < groups; group++) {
            drawMesh(block.mesh(group), block.image(group));
        }
        restore();
    }

    /**
     * Flushes earlier quads, then draws an icon in this scope. Returns false if the icon is clipped out or the
     * effect declines it. A 3D icon needs depth; for offscreen icons use {@link GuiLayer#offscreenWithDepth}.
     */
    public boolean item(ItemStack stack, float x, float y, float scale) {
        ensureOpen();
        requireGuiScope("item icons");
        flush();
        Rect scissor = currentScissor();
        if (empty(scissor)) return false;
        api.caps().require(CapabilityGroup.ITEM_EFFECT, "GUI item icon");
        float a = transform.a();
        float b = transform.b();
        float c = transform.c();
        float d = transform.d();
        if (b != 0.0f || c != 0.0f || a != d) {
            throw new IllegalArgumentException("GUI item icons require an uniform scale without rotation or shear");
        }
        float transformedX = a * x + transform.e();
        float transformedY = d * y + transform.f();
        float transformedScale = scale * a;
        if (!(transformedScale > 0.0f) || !Float.isFinite(transformedScale)) {
            throw new IllegalArgumentException("GUI item icon scale must be finite and positive");
        }
        return api.itemRender().drawGui(scope.pass(), stack, scope.guiWidth(), scope.guiHeight(),
                transformedX, transformedY, transformedScale, scissor);
    }

    public void flush() {
        ensureOpen();
        if (batch.isEmpty()) return;
        Rect scissor = currentScissor();
        if (empty(scissor)) {
            batch.clear();
            return;
        }

        scope.mesh().upload(batch.data(), null);
        viewProjection.set(projection);
        Uniforms uniforms = api.uniforms()
                .mat4("uViewProj", viewProjection)
                .mat4("uModel", IDENTITY)
                .vec3("uTint", GuiColor.red(tint) / 255.0f, GuiColor.green(tint) / 255.0f, GuiColor.blue(tint) / 255.0f)
                .f32("uAlpha", alpha)
                .i32("uPremultiplied", image.premultiplied() ? 1 : 0)
                .texture("image", image.texture(), null);
        api.draw(scope.pass(), withBias(new DrawCall(layer.program(), uniforms, scope.mesh(), blend, depth, Cull.NONE, 1,
                scissor != null, scissor)));
        batch.clear();
        flushPolicy.accept(stateKey(blend, depth, image));
        flushes++;
    }

    public int quads() {
        return totalQuads;
    }

    public GuiLayer layer() {
        return layer;
    }

    public int flushes() {
        return flushes;
    }

    void close() {
        if (closed) return;
        try {
            flush();
        } finally {
            closed = true;
        }
    }

    private void addRect(float x, float y, float width, float height, float u0, float v0, float u1, float v1) {
        if (isClipEmpty()) return;
        ensureCapacity();
        beginBatch();
        batch.addRect(transform, x, y, width, height, u0, v0, u1, v1, color);
        totalQuads++;
    }

    private void addGradientRect(float x, float y, float width, float height,
                                 int colorTopLeft, int colorTopRight, int colorBottomRight, int colorBottomLeft) {
        if (isClipEmpty()) return;
        ensureCapacity();
        beginBatch();
        batch.addQuad(transform, x, y, x + width, y, x + width, y + height, x, y + height,
                0.0f, 0.0f, 1.0f, 1.0f, colorTopLeft, colorTopRight, colorBottomRight, colorBottomLeft);
        totalQuads++;
    }

    private void addQuad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                         float u0, float v0, float u1, float v1) {
        if (isClipEmpty()) return;
        ensureCapacity();
        beginBatch();
        batch.addQuad(transform, x0, y0, x1, y1, x2, y2, x3, y3, u0, v0, u1, v1, color);
        totalQuads++;
    }

    private void ensureCapacity() {
        if (batch.quadCount() >= MAX_QUADS_PER_FLUSH) flush();
    }

    private void beginBatch() {
        if (batch.isEmpty()) flushPolicy.accept(stateKey(blend, depth, image));
    }

    private void setImage(GuiImage value) {
        if (image == value) return;
        Blend next = blendFor(chosen, value);
        flushBeforeStateChange(stateKey(next, depth, value));
        image = value;
        blend = next;
    }

    private void flushBeforeStateChange(FlushPolicy.Key next) {
        if (flushPolicy.shouldFlush(next, batch.quadCount(), MAX_QUADS_PER_FLUSH)) flush();
    }

    private FlushPolicy.Key stateKey(Blend blend, Depth depth, GuiImage image) {
        // pushClip/popClip already flush before changing the clip. Resolve its physical rectangle at draw
        // time only: vanilla may change a borrowed viewport, and a clipped glyph must not query GL per quad.
        return new FlushPolicy.Key(image, blend.ordinal(), depth.hashCode(), null);
    }

    private DrawCall withBias(DrawCall call) {
        return bias == null ? call : call.withBias(bias);
    }

    private void requireGuiScope(String what) {
        if (scope.world()) {
            throw new UnsupportedOperationException("a world-space canvas has no " + what
                    + ": both need the GUI projection, which a world scope replaces with the caller's MVP");
        }
    }

    private GuiScale.PixelRect currentPixelScissor() {
        if (clip.depth() == 0) return null;
        Rect viewport = scope.pass().viewport();
        return clip.toPixels(viewport.width(), viewport.height(), scope.guiWidth(), scope.guiHeight());
    }

    private boolean isClipEmpty() {
        if (clip.depth() == 0) return false;
        return clip.isEmpty() || clip.right() <= 0 || clip.bottom() <= 0
                || clip.left() >= scope.guiWidth() || clip.top() >= scope.guiHeight();
    }

    private static boolean empty(Rect scissor) {
        return scissor != null && (scissor.width() == 0 || scissor.height() == 0);
    }

    private Rect currentScissor() {
        GuiScale.PixelRect pixels = currentPixelScissor();
        return pixels == null ? null : new Rect(pixels.x(), pixels.y(), pixels.width(), pixels.height());
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("GuiCanvas is closed");
    }

    private static float[] identityMatrix() {
        float[] matrix = new float[16];
        matrix[0] = 1.0f;
        matrix[5] = 1.0f;
        matrix[10] = 1.0f;
        matrix[15] = 1.0f;
        return matrix;
    }
}
