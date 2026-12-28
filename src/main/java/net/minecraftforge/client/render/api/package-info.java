/**
 * The portable render API: what a mod that wants to draw says, independent of which backend is drawing.
 *
 * <p><b>Two lanes, and this is the forward one.</b> Old mods reach the frame through the GL shim
 * ({@code net.minecraftforge.client.render.shim}) and keep the vocabulary they always had: GL 2.1 plus
 * {@code ARB_framebuffer_object}, compatible and only ever repaired. This package is the other lane - target,
 * program, pass, mesh - and it is allowed to grow. The two share a state machine and a frame; they do not
 * accommodate each other.</p>
 *
 * <p><b>Vulkan conventions, on every backend.</b> The object model, explicit draw state, capability groups and
 * hidden synchronisation follow Vulkan's shape, and so does the portable semantic facade: y-down clip space, depth
 * in {@code [0, 1]}, counter-clockwise front faces in framebuffer coordinates, top-left target origins and
 * top-row-first uploads. Backends whose native space differs map these conventions internally; a mod must not
 * substitute GL's y-up or negative-one-to-one depth rules.</p>
 *
 * <p><b>Three contracts, with different strengths.</b></p>
 * <ul>
 *   <li><b>The objects and their meanings are a contract.</b> A {@code Target} is a set of attachments, a pass's
 *   attachment op owns the contents, barriers are the backend's business. Changing these is a breaking change, and
 *   {@code docs/render-api.md} §4.5 records how expensive each one is.</li>
 *   <li><b>The capabilities are a contract.</b> A group is either implemented exactly or refused by name; nothing is
 *   approximated, and nothing falls back silently.</li>
 *   <li><b>The accepted shader surface is <em>not</em> a contract.</b> What GLSL the preprocessor understands improves
 *   with evidence. What is promised is the manner of failure: a compile that fails says which construct it could not
 *   rewrite, and never draws something quietly wrong.</li>
 * </ul>
 *
 * <p><b>One hard rule that is invisible in the types.</b> There is no barrier, no fence and no dependency object in
 * this API, and that is deliberate: a backend derives synchronisation from what each recorded operation reads and
 * writes. Letting a mod declare dependencies would be more expressive and could not be taken back afterwards, because
 * every mod that used it would break.</p>
 */
package net.minecraftforge.client.render.api;
