package net.minecraftforge.client.render.gui;

/** Mutable counters the layer keeps; {@link GuiLayer#diagnostics()} hands out an immutable snapshot. */
final class GuiCounters {
    long textHits;
    long textMisses;
    long textEvictions;
    int textEntries;
    int missingGlyphs;
    long blockBuilds;
    long blockQuads;
    int openBlocks;
    int openOffscreens;
}
