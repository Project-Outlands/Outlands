package net.minecraftforge.client.chat.suggestion;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiTextField;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * Pluggable UI renderer interface for command completion.
 *
 * <p>Third-party mods that wish to provide their own command completion UI (e.g. ModernUI, custom
 * command palettes) can implement this interface and register a factory via
 * {@link CommandCompletionUiRegistry#register(Factory, int)} while reusing
 * {@link CommandCompletionSession} for all Brigadier parsing, networking, and history.</p>
 */
@SideOnly(Side.CLIENT)
public interface ICommandCompletionUi
{
    /** Return false when another controller owns this field (including its network requests). */
    default boolean usesSession() { return true; }

    /** Number of candidates visible at once; used as the keyboard page size. */
    default int getVisibleRowCount(GuiTextField field, CompletionSnapshot snapshot) { return 10; }

    /**
     * Renders inline ghost autosuggestion text behind/after the cursor.
     */
    void renderGhostText(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot);

    /**
     * Renders syntax-highlighted command text over the input field.
     */
    void renderSyntaxHighlight(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot);

    /**
     * Renders the dropdown list, tooltips, error bar, usage hints, or history-search header.
     */
    void renderOverlay(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot, int mouseX, int mouseY);

    /**
     * Handles mouse wheel scrolling. Returns {@code true} if the event was consumed.
     */
    boolean handleMouseWheel(GuiTextField field, CompletionSnapshot snapshot, int mouseX, int mouseY, int wheelDelta);

    /**
     * Handles mouse click on the overlay. Returns a {@link CommandCompletionSession.TextEdit} if a suggestion was clicked.
     */
    @javax.annotation.Nullable
    CommandCompletionSession.TextEdit handleMouseClick(
            GuiTextField field,
            CommandCompletionSession session,
            CompletionSnapshot snapshot,
            int mouseX,
            int mouseY,
            int mouseButton
    );

    @FunctionalInterface
    interface Factory
    {
        ICommandCompletionUi create(GuiTextField field, CommandCompletionSession session);
    }
}
