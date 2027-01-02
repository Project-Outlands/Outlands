package net.minecraftforge.client.render.gui;

import net.minecraftforge.client.render.api.Mesh;
import net.minecraftforge.client.render.api.Pass;

/** What a canvas needs from the scope that owns its pass and its dynamic mesh. */
interface GuiScope {
    Pass pass();

    Mesh mesh();

    /** The logical GUI size, for clip and item icons. Zero in a world scope, which has neither. */
    int guiWidth();

    int guiHeight();

    /** Whether this is a world-space scope: no clip stack and no item icons, both of which need a GUI projection. */
    boolean world();
}
