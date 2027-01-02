package net.minecraftforge.client.render.gui;

/**
 * What the layer has done so far, for a debug overlay and for telling "nothing was drawn" from "nothing was
 * cached". A snapshot: it does not change after it was taken.
 *
 * <p>Per-scope numbers stay on the scope: {@link GuiCanvas#quads()} and {@link GuiCanvas#flushes()} answer for one
 * canvas, this answers for everything the layer owns.</p>
 *
 * @param textHits       strings served from the text cache
 * @param textMisses     strings that had to be laid out
 * @param textEvictions  cached strings dropped to stay inside the cache bound
 * @param textEntries    strings cached right now
 * @param missingGlyphs  distinct glyphs reported as missing so far
 * @param blockBuilds    retained-block rebuilds
 * @param blockQuads     quads uploaded by those rebuilds
 * @param openBlocks     retained blocks that have not been closed
 * @param openOffscreens picture-in-picture targets that have not been closed
 */
public record GuiDiagnostics(long textHits, long textMisses, long textEvictions, int textEntries, int missingGlyphs,
                             long blockBuilds, long blockQuads, int openBlocks, int openOffscreens) {}
