package net.minecraftforge.client.render.font;

/** Identifies one of the two shared Minecraft client fonts. */
public enum FontRole {
    /** Text in ordinary game screens and the HUD. */
    DEFAULT("textures/font/ascii.png"),
    /** Enchantment names in the enchanting table. */
    ENCHANTING("textures/font/ascii_sga.png");

    final String texture;

    FontRole(String texture) {
        this.texture = texture;
    }
}
