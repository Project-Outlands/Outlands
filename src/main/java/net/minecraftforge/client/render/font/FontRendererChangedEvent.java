package net.minecraftforge.client.render.font;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.eventhandler.Event;

/** Posted on the client thread after a committed switch or an active font layout change. */
public final class FontRendererChangedEvent extends Event {
    public enum Reason { SELECTION, RELOAD, METRICS }

    private final FontRole role;
    private final ResourceLocation previousId;
    private final ResourceLocation currentId;
    private final long layoutVersion;
    private final Reason reason;

    FontRendererChangedEvent(FontRole role, ResourceLocation previousId, ResourceLocation currentId,
                             long layoutVersion, Reason reason) {
        this.role = role;
        this.previousId = previousId;
        this.currentId = currentId;
        this.layoutVersion = layoutVersion;
        this.reason = reason;
    }

    public FontRole getRole() { return role; }
    public ResourceLocation getPreviousId() { return previousId; }
    public ResourceLocation getCurrentId() { return currentId; }
    public long getLayoutVersion() { return layoutVersion; }
    public Reason getReason() { return reason; }
}
