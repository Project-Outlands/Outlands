/**
 * Portable, ordered rendering. Use {@link net.minecraftforge.client.render.api.RenderApi#get()} and check
 * {@link net.minecraftforge.client.render.api.CapabilityGroup#CORE} before registering a renderer. Query
 * additional groups for additional features, not a backend name or a native graphics version.
 *
 * <h2>Drawing</h2>
 * <p>A {@link net.minecraftforge.client.render.api.Pass} defines the target, attachment operations and optional
 * engine boundary. Ordinary draws stay interleaved with game rendering. An anchored pass records for its
 * boundary; closing seals the recording rather than cancelling it. Each submission retains its geometry version, uniform values and
 * resource bindings. Sampled image contents follow execution order. The backend owns synchronization and
 * retirement; see {@link net.minecraftforge.client.render.api.RenderApi} for threading and handle lifetime.</p>
 *
 * <h2>Coordinates and state</h2>
 * <p>Normalized device coordinates have Y down and depth in {@code [0, 1]}. Front faces are counter-clockwise
 * in framebuffer coordinates. Rectangles use the top left of the actual draw destination; texture {@code v=0}
 * is the top edge. Upload tightly packed rows from top to bottom. Do not compensate for a native backend's
 * coordinate system. {@code COLOR_4UB} is four bytes in R, G, B, A order, not a packed Java ARGB integer.</p>
 *
 * <p>Draw state is explicit, not inherited. Blend and colour write mask apply to all colour attachments. Use
 * fragment {@code discard} for alpha testing. A stencil test requires a stencil attachment. UNORM preserves
 * channel values; sRGB sampling decodes colour and sRGB attachment writes encode it. Unsupported combinations
 * must be refused rather than silently approximated.</p>
 *
 * <p>{@link net.minecraftforge.client.render.api.ProgramDesc} describes the minimum shader and vertex inputs.
 * Native attribute slots, format codes and additional shader syntax are not portable interfaces.</p>
 */
package net.minecraftforge.client.render.api;
