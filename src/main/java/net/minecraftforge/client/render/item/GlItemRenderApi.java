package net.minecraftforge.client.render.item;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderItem;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.world.World;
import net.minecraftforge.client.render.api.Blend;
import net.minecraftforge.client.render.api.CapabilityGroup;
import net.minecraftforge.client.render.api.Cull;
import net.minecraftforge.client.render.api.Depth;
import net.minecraftforge.client.render.api.DrawCall;
import net.minecraftforge.client.render.api.IndexType;
import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.MeshDesc;
import net.minecraftforge.client.render.api.Pass;
import net.minecraftforge.client.render.api.PassDesc;
import net.minecraftforge.client.render.api.Program;
import net.minecraftforge.client.render.api.ProgramDesc;
import net.minecraftforge.client.render.api.Rect;
import net.minecraftforge.client.render.api.RenderApi;
import net.minecraftforge.client.render.api.Stage;
import net.minecraftforge.client.render.api.Texture;
import net.minecraftforge.client.render.api.Topology;
import net.minecraftforge.client.render.api.Uniforms;
import net.minecraftforge.client.render.vertex.VertexLayout;
import net.minecraftforge.client.resource.ResourceReloadVersion;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.BufferUtils;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * GL implementation of the built-in item effect. The shader is an implementation detail of this backend.
 *
 * <p><b>What is cached, and what is not.</b> A mesh is cached per item, damage value, NBT, transform and the model
 * object the perspective returned - but only when the item's own model carries vanilla's empty override list and
 * the override resolution returned that same object. Anything else can depend on who holds the stack and which world
 * it is in, whatever the selected model reports about itself, so its mesh is rebuilt for each draw and released
 * afterwards. The perspective's matrix is never cached: every draw asks for it, including a cache hit.</p>
 *
 * <p><b>Tint is asked for on every draw.</b> A color handler may read anything a stack carries, so the colours a
 * mesh was baked with are compared with the handler's current answers on every draw, once per tint index the quads
 * use, and the mesh is uploaded again only when an answer changed. A quad without a tint index never reaches a
 * handler.</p>
 *
 * <p><b>Lighting.</b> The effect lights a world item with a fixed directional term rather than the lightmap, and a GUI
 * item unlit. That is the current shader's simplification, not part of the effect's contract.</p>
 */
public final class GlItemRenderApi implements ItemRenderApi, IResourceManagerReloadListener {

    private static final Logger LOGGER = LogManager.getLogger("RenderApi/GL");
    private static final AtomicBoolean REPORTED_LOOKUP_FAILURE = new AtomicBoolean();

    private final RenderApi api;
    private final VertexLayout layout = VertexLayout.of(DefaultVertexFormats.POSITION_TEX_COLOR_NORMAL);
    private final Matrix4f viewProjection = new Matrix4f();
    private final Matrix4f modelView = new Matrix4f();
    private final Matrix4f guiProjection = new Matrix4f();
    private final Matrix4f guiModel = new Matrix4f();
    private final ItemMeshCache cache = new ItemMeshCache();
    private Program program;
    private Texture texture;
    private ResourceReloadVersion reloads;
    private boolean closed;

    public GlItemRenderApi(RenderApi api) {
        this.api = api;
    }

    @Override
    public boolean isAvailable() {
        return !closed && api.caps().supports(CapabilityGroup.ITEM_EFFECT);
    }

    @Override
    public boolean canRender(ItemStack stack, @Nullable World world, @Nullable EntityLivingBase entity) {
        Selection selection = select(stack, world, entity);
        // No transform and no destination are known here: a perspective can still answer with a built-in renderer,
        // and a 3D icon can still meet a target without depth. Only a draw settles those.
        return selection != null && !selection.model().isBuiltInRenderer();
    }

    /** The item's own model and the one its overrides selected for this holder and world. */
    private record Selection(IBakedModel original, IBakedModel model) {
        /** Whether every holder and world gets this very model, which is what makes its mesh cacheable. */
        boolean cacheable() {
            ItemOverrideList overrides = original == null ? null : original.getOverrides();
            // Only vanilla's own list is known to return the original model when it holds no entries.
            return overrides != null && overrides.getClass() == ItemOverrideList.class
                    && overrides.getOverrides().isEmpty() && model == original;
        }
    }

    /** What one draw works with: the selection, the model the requested perspective returned, and its matrix. */
    private record Placed(Selection selection, ItemCameraTransforms.TransformType transform,
                          IBakedModel model, Matrix4f perspective) {}

    /** Selects the model once; null declines the item. */
    private @Nullable Selection select(ItemStack stack, @Nullable World world, @Nullable EntityLivingBase entity) {
        if (!isAvailable() || stack == null || stack.isEmpty() || stack.hasEffect()) return null;
        try {
            RenderItem renderItem = Minecraft.getMinecraft().getRenderItem();
            IBakedModel original = renderItem.getItemModelMesher().getItemModel(stack);
            IBakedModel model = renderItem.getItemModelWithOverrides(stack, world, entity);
            return model == null ? null : new Selection(original, model);
        } catch (Throwable failure) {
            reportLookupFailure(failure);
            return null;
        }
    }

    /**
     * Asks the selected model for the requested perspective - once per draw, and on a cache hit as well. Null
     * declines the item. The returned model is the one whose quads are drawn, and the one every decision about this
     * draw is made on: a perspective that swaps in another model cannot smuggle 3D quads past a colour-only target,
     * or a built-in renderer past the effect.
     */
    private @Nullable Placed place(@Nullable Selection selection, ItemCameraTransforms.TransformType transform) {
        if (selection == null) return null;
        try {
            Pair<? extends IBakedModel, javax.vecmath.Matrix4f> pair = selection.model().handlePerspective(transform);
            IBakedModel model = pair == null ? null : pair.getLeft();
            if (model == null || model.isBuiltInRenderer()) return null;
            Matrix4f perspective = pair.getRight() == null ? new Matrix4f() : toJoml(pair.getRight());
            return new Placed(selection, transform, model, perspective);
        } catch (Throwable failure) {
            reportLookupFailure(failure);
            return null;
        }
    }

    /** Falling back to the legacy renderer is the right answer; doing it silently is not. */
    private static void reportLookupFailure(Throwable failure) {
        // The mod would otherwise see an item that renders through the old path with no hint as to why.
        if (REPORTED_LOOKUP_FAILURE.compareAndSet(false, true)) {
            LOGGER.warn("the built-in item effect could not read an item model and fell back to the legacy"
                    + " renderer; further failures of this kind are silent", failure);
        }
    }

    @Override
    public boolean drawWorld(@Nullable Pass pass, ItemStack stack, Matrix4fc viewProjection, Matrix4fc model,
                             ItemCameraTransforms.TransformType transform, @Nullable World world,
                             @Nullable EntityLivingBase entity) {
        Placed placed = place(select(stack, world, entity), transform);
        if (placed == null) return false;
        Entry entry = mesh(placed, stack);
        modelView.set(model).mul(placed.perspective()).translate(-0.5f, -0.5f, -0.5f);
        this.viewProjection.set(viewProjection).mul(modelView);
        draw(pass, entry, this.viewProjection, modelView, Depth.READ_WRITE, 0.0f, null);
        return true;
    }

    @Override
    public boolean drawGui(@Nullable Pass pass, ItemStack stack, int guiWidth, int guiHeight, float x, float y, float scale,
                           @Nullable Rect scissor) {
        if (guiWidth <= 0 || guiHeight <= 0) return false;
        // Vanilla asks for a GUI model with no world and no holder, and an override that depends on either would give
        // a different model than the one the legacy path draws.
        Placed placed = place(select(stack, null, null), ItemCameraTransforms.TransformType.GUI);
        if (placed == null) return false;
        // Query and draw through the same pass. Only the implicit current pass belongs to us.
        try (Pass current = pass == null ? api.pass(PassDesc.current()) : null) {
            Pass destination = pass == null ? current : pass;
            boolean gui3d = placed.model().isGui3d();
            if (gui3d && !destination.hasDepth()) return false;

            Entry entry = mesh(placed, stack);
            guiProjection(guiWidth, guiHeight, guiProjection);
            guiModel.identity().translate(x, y, -1900.0f).scale(scale, scale, 1.0f)
                    .translate(8.0f, 8.0f, 0.0f).scale(1.0f, -1.0f, 1.0f).scale(16.0f, 16.0f, 16.0f)
                    .mul(placed.perspective()).translate(-0.5f, -0.5f, -0.5f);
            viewProjection.set(guiProjection).mul(guiModel);
            draw(destination, entry, viewProjection, guiModel, gui3d ? Depth.READ_WRITE : Depth.OFF, 1.0f, scissor);
            return true;
        }
    }

    /** GUI pixels to Vulkan clip space: origin at the top left, y growing downwards. */
    static Matrix4f guiProjection(int guiWidth, int guiHeight, Matrix4f destination) {
        // Vanilla's GUI camera looks down -Z with a -2000 model-view offset and a +100 item offset.
        // Keeping that view convention makes smaller depth the nearer face, as in the world pass.
        return destination.setOrtho(0.0f, guiWidth, 0.0f, guiHeight, 1000.0f, 3000.0f, true);
    }

    private void draw(@Nullable Pass pass, Entry entry, Matrix4fc viewProjection, Matrix4fc model, Depth depth,
                      float unlit, @Nullable Rect scissor) {
        try {
            Uniforms uniforms = api.uniforms()
                    .mat4("uViewProj", viewProjection)
                    .mat4("uModel", model)
                    .f32("uUnlit", unlit)
                    .texture("image", texture(), null);
            DrawCall call = scissor == null
                    ? new DrawCall(program(), uniforms, entry.mesh(), Blend.ALPHA, depth, Cull.NONE, 1, false, null)
                    : new DrawCall(program(), uniforms, entry.mesh(), Blend.ALPHA, depth, Cull.NONE, 1, true, scissor);
            if (pass != null) {
                api.draw(pass, call);
            } else {
                try (Pass current = api.pass(PassDesc.current())) {
                    api.draw(current, call);
                }
            }
        } finally {
            if (!entry.cached()) entry.mesh().close();
        }
    }

    private Entry mesh(Placed placed, ItemStack stack) {
        ensureRegistered();
        // The key names the model whose quads the mesh holds; the matrix that placed it is not part of it.
        ItemKey key = placed.selection().cacheable()
                ? new ItemKey(stack.getItem(), stack.getMetadata(), tagKey(stack), placed.transform(), placed.model())
                : null;
        Entry cached = key == null ? null : cache.get(key);
        if (cached != null) {
            cached.retint(stack);
            return cached;
        }

        List<BakedQuad> quads = quads(placed.model());
        int[] indices = tintIndices(quads);
        Entry entry = new Entry(api.mesh(new MeshDesc(layout, IndexType.NONE, Topology.TRIANGLES)), quads, indices,
                resolve(stack, indices), key != null);
        try {
            bake(entry.mesh(), quads, indices, entry.colors());
        } catch (RuntimeException | Error failure) {
            entry.mesh().close();
            throw failure;
        }
        if (key != null) cache.put(key, entry);
        return entry;
    }

    private static List<BakedQuad> quads(IBakedModel model) {
        List<BakedQuad> quads = new ArrayList<>();
        for (EnumFacing facing : EnumFacing.values()) {
            quads.addAll(model.getQuads(null, facing, 0L));
        }
        quads.addAll(model.getQuads(null, null, 0L));
        return quads;
    }

    /** The distinct tint indices among the quads, in the order they first appear. */
    private static int[] tintIndices(List<BakedQuad> quads) {
        List<Integer> distinct = new ArrayList<>();
        for (BakedQuad quad : quads) {
            if (quad.hasTintIndex() && !distinct.contains(quad.getTintIndex())) {
                distinct.add(quad.getTintIndex());
            }
        }
        int[] indices = new int[distinct.size()];
        for (int i = 0; i < indices.length; i++) indices[i] = distinct.get(i);
        return indices;
    }

    /** The current RGB of every tint index the quads use. Each index asks the color handler once; none asks at all. */
    private static int[] resolve(ItemStack stack, int[] indices) {
        int[] colors = new int[indices.length];
        if (indices.length == 0) return colors;
        var itemColors = Minecraft.getMinecraft().getItemColors();
        for (int i = 0; i < indices.length; i++) colors[i] = itemColors.colorMultiplier(stack, indices[i]) & 0xFFFFFF;
        return colors;
    }

    private static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
        return -1;
    }

    private void bake(Mesh mesh, List<BakedQuad> quads, int[] indices, int[] colors) {
        ByteBuffer vertices = BufferUtils.createByteBuffer(quads.size() * 6 * layout.stride())
                .order(ByteOrder.nativeOrder());
        int[] order = {0, 1, 2, 0, 2, 3};
        for (BakedQuad quad : quads) {
            int[] data = quad.getVertexData();
            ByteBuffer bytes = ByteBuffer.allocate(data.length * 4).order(ByteOrder.nativeOrder());
            bytes.asIntBuffer().put(data);
            VertexFormat format = quad.getFormat();
            int stride = format.getSize();
            int colorOffset = format.hasColor() ? format.getColorOffset() : -1;
            int uvOffset = format.hasUvOffset(0) ? format.getUvOffsetById(0) : -1;
            var normal = quad.getFace().getDirectionVec();
            int tint = quad.hasTintIndex() ? colors[indexOf(indices, quad.getTintIndex())] : 0xFFFFFF;
            int tr = (tint >>> 16) & 0xFF;
            int tg = (tint >>> 8) & 0xFF;
            int tb = tint & 0xFF;
            for (int vertex : order) {
                int base = vertex * stride;
                float x = bytes.getFloat(base);
                float y = bytes.getFloat(base + 4);
                float z = bytes.getFloat(base + 8);
                float u = uvOffset >= 0 ? bytes.getFloat(base + uvOffset) : 0.0f;
                float v = uvOffset >= 0 ? bytes.getFloat(base + uvOffset + 4) : 0.0f;
                int packed = colorOffset >= 0 ? bytes.getInt(base + colorOffset) : -1;
                int qr = packed & 0xFF;
                int qg = (packed >>> 8) & 0xFF;
                int qb = (packed >>> 16) & 0xFF;
                int qa = (packed >>> 24) & 0xFF;
                int r = qr * tr / 255;
                int g = qg * tg / 255;
                int b = qb * tb / 255;
                int a = qa * 0xFF / 255;
                vertices.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v)
                        .put((byte) r).put((byte) g).put((byte) b).put((byte) a)
                        .put((byte) normal.getX()).put((byte) normal.getY()).put((byte) normal.getZ()).put((byte) 0);
            }
        }
        vertices.flip();
        mesh.upload(vertices, null);
    }

    /**
     * The stack's NBT as a value.
     *
     * <p>{@code NBTTagCompound} compares by identity, so a key holding the compound would miss for every equal stack
     * that is not the same object - which is every stack. The text form is the value, and building it costs less than
     * the deep copy the key used to take on every draw.</p>
     */
    private static @Nullable String tagKey(ItemStack stack) {
        return stack.hasTagCompound() ? stack.getTagCompound().toString() : null;
    }

    static Matrix4f toJoml(javax.vecmath.Matrix4f matrix) {
        float[] values = new float[16];
        float[] column = new float[4];
        for (int index = 0; index < 4; index++) {
            matrix.getColumn(index, column);
            System.arraycopy(column, 0, values, index * 4, 4);
        }
        return new Matrix4f().set(values);
    }

    private Program program() {
        if (program == null) program = createProgram();
        return program;
    }

    private Texture texture() {
        if (texture == null) texture = api.importTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
        return texture;
    }

    private Program createProgram() {
        EnumMap<Stage, String> sources = new EnumMap<>(Stage.class);
        sources.put(Stage.VERTEX, """
                #version 150
                in vec3 position;
                in vec2 uv0;
                in vec4 color;
                in vec3 normal;
                uniform mat4 uViewProj;
                uniform mat4 uModel;
                out vec2 vUv;
                out vec4 vColor;
                out vec3 vNormal;
                void main() {
                  gl_Position = uViewProj * vec4(position, 1.0);
                  vUv = uv0;
                  vColor = color;
                  vNormal = (uModel * vec4(normal, 0.0)).xyz;
                }
                """);
        sources.put(Stage.FRAGMENT, """
                #version 150
                in vec2 vUv;
                in vec4 vColor;
                in vec3 vNormal;
                uniform sampler2D image;
                uniform float uUnlit;
                out vec4 fragColor;
                void main() {
                  vec4 texel = texture(image, vUv);
                  if (texel.a < 0.1) discard;
                  float diffuse = 0.65 + 0.35 * max(dot(normalize(vNormal), normalize(vec3(0.3, 0.8, 0.4))), 0.0);
                  float lighting = mix(diffuse, 1.0, uUnlit);
                  fragColor = vec4(texel.rgb * vColor.rgb * lighting, texel.a * vColor.a);
                }
                """);
        return api.program(new ProgramDesc(sources, layout));
    }

    private void ensureRegistered() {
        if (reloads == null) {
            reloads = ResourceReloadVersion.track(Minecraft.getMinecraft().getResourceManager());
            reloads.addListener(this);
        }
    }

    @Override
    public void onResourceManagerReload(IResourceManager manager) {
        // Baked models/UVs can change; the atlas handle resolves the new image at the same location.
        cache.close();
    }

    /** Releases only this effect's acquisitions while the GL context still exists. */
    public void close() {
        if (closed) return;
        closed = true;
        if (reloads != null) reloads.removeListener(this);
        cache.close();
        if (texture != null) {
            texture.close();
            texture = null;
        }
        if (program != null) {
            program.close();
            program = null;
        }
    }

    /** The model is compared by identity: a mod's baked model may define equality any way it likes. */
    private static final class ItemKey {
        private final Item item;
        private final int metadata;
        private final @Nullable String tag;
        private final ItemCameraTransforms.TransformType transform;
        private final IBakedModel model;

        private ItemKey(Item item, int metadata, @Nullable String tag,
                        ItemCameraTransforms.TransformType transform, IBakedModel model) {
            this.item = item;
            this.metadata = metadata;
            this.tag = tag;
            this.transform = transform;
            this.model = model;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof ItemKey key)) return false;
            return metadata == key.metadata && item.equals(key.item) && Objects.equals(tag, key.tag)
                    && transform == key.transform && model == key.model;
        }

        @Override
        public int hashCode() {
            return Objects.hash(item, metadata, tag, transform, System.identityHashCode(model));
        }
    }

    /**
     * One mesh and what its vertex colours were baked from. A cached entry keeps its quads: a color handler may read
     * anything the stack carries, so its colours are asked for again on every draw, and the same answers that are
     * compared with the baked ones are the ones a new upload is baked from.
     */
    private final class Entry {
        private final Mesh mesh;
        private final List<BakedQuad> quads;
        private final int[] indices;
        private final int[] colors;
        private final boolean cached;

        Entry(Mesh mesh, List<BakedQuad> quads, int[] indices, int[] colors, boolean cached) {
            this.mesh = mesh;
            this.quads = quads;
            this.indices = indices;
            this.colors = colors;
            this.cached = cached;
        }

        Mesh mesh() { return mesh; }

        boolean cached() { return cached; }

        int[] colors() { return colors; }

        /**
         * Re-evaluates the tint of a cached entry. The mesh is uploaded again only when an answer changed, and the
         * entry stays the one the cache holds: neither the count nor the time nor a colour variant adds an entry.
         * An upload publishes a new version, so draws already submitted keep the colours they were given.
         */
        void retint(ItemStack stack) {
            int[] current = resolve(stack, indices);
            if (Arrays.equals(current, colors)) return;
            bake(mesh, quads, indices, current);
            System.arraycopy(current, 0, colors, 0, colors.length);
        }
    }

    private static final class ItemMeshCache {
        private final LinkedHashMap<ItemKey, Entry> entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<ItemKey, Entry> eldest) {
                if (size() <= 256) return false;
                eldest.getValue().mesh().close();
                return true;
            }
        };

        private Entry get(ItemKey key) {
            return entries.get(key);
        }

        private void put(ItemKey key, Entry entry) {
            Entry previous = entries.put(key, entry);
            if (previous != null) previous.mesh().close();
        }

        private void close() {
            for (Entry entry : entries.values()) entry.mesh().close();
            entries.clear();
        }
    }
}
