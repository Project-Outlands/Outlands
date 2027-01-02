package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.suggestion.Suggestion;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiPageButtonList;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.util.TabCompleter;
import net.minecraftforge.common.ForgeEarlyConfig;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.input.Keyboard;

/**
 * Unified GUI adapter binding a {@link GuiTextField} to a headless {@link CommandCompletionSession}
 * and pluggable {@link ICommandCompletionUi}.
 *
 * <p>Provides Zsh-style ergonomics across {@code GuiChat}, {@code GuiCommandBlock}, and
 * {@code GuiEditCommandBlockMinecart}:</p>
 * <ul>
 *   <li>{@code Tab} / {@code Shift+Tab}: LCP expansion then menu cycling</li>
 *   <li>{@code →} / {@code Ctrl+→} at end-of-line: accept full or next-word ghost autosuggestion</li>
 *   <li>Configured history-search key (default {@code Ctrl+R}): reverse incremental fuzzy search over command history</li>
 *   <li>{@code ↑} / {@code ↓}: navigate open menu, or prefix-filtered history when closed</li>
 *   <li>{@code PageUp} / {@code PageDown}: move one visible page through the open menu</li>
 *   <li>{@code Home} / {@code End}: jump to the first or last candidate</li>
 *   <li>{@code Esc}: first dismisses completion/history overlay, second closes GUI</li>
 * </ul>
 */
@SideOnly(Side.CLIENT)
public class CommandCompletionController implements GuiPageButtonList.GuiResponder
{
    private final GuiTextField field;
    private final TabCompleter tabCompleter;
    private final CommandCompletionSession session;
    private final ICommandCompletionUi ui;
    private final Runnable onTextMutated;
    private boolean applyingEdit;

    private String historySearchPrefix = null;
    private int historyPrefixIndex = -1;

    public CommandCompletionController(
            GuiTextField field,
            TabCompleter tabCompleter,
            boolean commandBlockMode,
            Runnable onTextMutated
    )
    {
        this.field = field;
        this.tabCompleter = tabCompleter;
        this.onTextMutated = onTextMutated != null ? onTextMutated : () -> {};
        this.session = new CommandCompletionSession(commandBlockMode, tabCompleter::getTargetBlockPos);
        this.ui = CommandCompletionUiRegistry.create(field, this.session);
        this.field.setGuiResponder(this);
    }

    public boolean isEnabled()
    {
        return this.ui.usesSession();
    }

    public boolean isBoundTo(GuiTextField input)
    {
        return this.field == input;
    }

    public CommandCompletionSession getSession()
    {
        return this.session;
    }

    public ICommandCompletionUi getUi()
    {
        return this.ui;
    }

    @Override
    public void setEntryValue(int id, boolean value) {}

    @Override
    public void setEntryValue(int id, float value) {}

    @Override
    public void setEntryValue(int id, String value)
    {
        if (this.applyingEdit) return;
        resetPrefixHistory();
        refresh();
    }

    public void refresh()
    {
        if (!isEnabled())
        {
            this.session.hide();
            return;
        }
        this.session.updateInput(this.field.getText(), this.field.getCursorPosition(), false);
    }

    public void onServerCompletions(String... completions)
    {
        this.tabCompleter.resetRequested();
        if (!isEnabled())
        {
            return;
        }
        this.session.onLegacyServerCompletions(completions);
    }

    /**
     * Records a submitted command into {@link CommandHistory}.
     */
    public void onCommandSubmitted(String text)
    {
        if (text != null && !text.isEmpty() && (this.session.isCommandBlockMode() || text.startsWith("/")))
        {
            CommandHistory.getInstance().record(text);
        }
    }

    /**
     * Handles keyboard events. Returns {@code true} if the event was consumed by the completion UI.
     */
    public boolean handleKeyTyped(char typedChar, int keyCode)
    {
        if (!isEnabled())
        {
            return false;
        }

        // Configured history-search key (Ctrl+R by default): toggle zsh reverse-i-search over command history.
        if (CommandHistorySearchKey.matches(keyCode))
        {
            CommandCompletionSession.TextEdit restore = this.session.toggleHistorySearch();
            if (restore != null)
            {
                applyEdit(restore);
            }
            return true;
        }

        // Tab (15): optional ghost accept (when configured for TAB/BOTH and no menu selection), else LCP / menu cycling
        if (keyCode == 15)
        {
            if (isGhostAcceptEnabled()
                    && (ForgeEarlyConfig.commandGhostAcceptKey == ForgeEarlyConfig.GhostAcceptKey.TAB
                        || ForgeEarlyConfig.commandGhostAcceptKey == ForgeEarlyConfig.GhostAcceptKey.BOTH)
                    && this.session.getSnapshot().selectedSuggestion() == null
                    && this.field.getCursorPosition() == this.field.getText().length())
            {
                CommandCompletionSession.TextEdit ghostEdit = this.session.acceptGhostSuggestion();
                if (ghostEdit != null)
                {
                    applyEdit(ghostEdit);
                    return true;
                }
            }
            if (this.session.isVisible())
            {
                CommandCompletionSession.TextEdit edit = this.session.computeTabAction(GuiScreen.isShiftKeyDown());
                if (edit != null)
                {
                    applyEdit(edit);
                }
                return true;
            }
            // A pending Brigadier request must not fall through to vanilla's second Tab request.
            if (this.field.getText().startsWith("/") || this.session.isCommandBlockMode())
            {
                this.session.updateInput(this.field.getText(), this.field.getCursorPosition(), true);
                return true;
            }
            return false;
        }

        // Esc (1): cancel history search (restoring original draft) or dismiss dropdown first
        if (keyCode == 1)
        {
            if (this.session.isHistorySearchMode())
            {
                CommandCompletionSession.TextEdit restore = this.session.cancelHistorySearch();
                if (restore != null)
                {
                    applyEdit(restore);
                }
                return true;
            }
            if (this.session.isVisible())
            {
                this.session.hide();
                return true;
            }
            return false;
        }

        // Enter / Numpad Enter (28 / 156): confirm highlighted candidate if menu is active
        if (keyCode == 28 || keyCode == 156)
        {
            Suggestion selected = this.session.getSnapshot().selectedSuggestion();
            if (selected != null)
            {
                applyEdit(this.session.buildApplyEdit(selected, true));
                return true;
            }
            String submitted = this.field.getText();
            // Chat commands are recorded once in ClientCommandHandler#executeCommand; record command-block inputs here.
            if (this.session.isCommandBlockMode())
            {
                onCommandSubmitted(submitted);
            }
            return false;
        }

        // Right Arrow (205) at end of line: accept zsh ghost autosuggestion (when configured for RIGHT/BOTH)
        if (keyCode == 205
                && isGhostAcceptEnabled()
                && (ForgeEarlyConfig.commandGhostAcceptKey == ForgeEarlyConfig.GhostAcceptKey.RIGHT
                    || ForgeEarlyConfig.commandGhostAcceptKey == ForgeEarlyConfig.GhostAcceptKey.BOTH)
                && this.field.getCursorPosition() == this.field.getText().length())
        {
            CommandCompletionSession.TextEdit edit = GuiScreen.isCtrlKeyDown()
                    ? this.session.acceptGhostNextWord()
                    : this.session.acceptGhostSuggestion();
            if (edit != null)
            {
                applyEdit(edit);
                return true;
            }
            return false;
        }

        // Up Arrow (200)
        if (keyCode == 200)
        {
            if (this.session.isVisible())
            {
                // List grows upward, so Up moves to the next (higher) item
                this.session.selectNext();
                return true;
            }
            // Prefix-filtered history search when input already starts with a command
            if (tryPrefixHistoryStep(1))
            {
                return true;
            }
            return false;
        }

        // Down Arrow (208)
        if (keyCode == 208)
        {
            if (this.session.isVisible())
            {
                this.session.selectPrev();
                return true;
            }
            if (tryPrefixHistoryStep(-1))
            {
                return true;
            }
            return false;
        }

        // PageUp / PageDown (201 / 209): move one UI-visible page without wrapping.
        if (keyCode == Keyboard.KEY_PRIOR || keyCode == Keyboard.KEY_NEXT)
        {
            if (!this.session.isVisible())
            {
                return false;
            }
            int pageSize = Math.max(1, this.ui.getVisibleRowCount(this.field, this.session.getSnapshot()));
            this.session.moveSelection(keyCode == Keyboard.KEY_PRIOR ? pageSize : -pageSize);
            return true;
        }

        // Home / End (199 / 207): jump to the first or last candidate.
        if (keyCode == Keyboard.KEY_HOME || keyCode == Keyboard.KEY_END)
        {
            if (!this.session.isVisible())
            {
                return false;
            }
            if (keyCode == Keyboard.KEY_HOME)
            {
                this.session.selectFirst();
            }
            else
            {
                this.session.selectLast();
            }
            return true;
        }

        return false;
    }

    public boolean handleMouseWheel(int mouseX, int mouseY, int wheelDelta)
    {
        if (!isEnabled())
        {
            return false;
        }
        return this.ui.handleMouseWheel(this.field, this.session.getSnapshot(), mouseX, mouseY, wheelDelta);
    }

    public boolean handleMouseClicked(int mouseX, int mouseY, int mouseButton)
    {
        if (!isEnabled())
        {
            return false;
        }
        CommandCompletionSession.TextEdit edit = this.ui.handleMouseClick(
                this.field,
                this.session,
                this.session.getSnapshot(),
                mouseX,
                mouseY,
                mouseButton
        );
        if (edit != null)
        {
            applyEdit(edit);
            return true;
        }
        return false;
    }

    public void drawGhostText(FontRenderer fontRenderer)
    {
        if (isEnabled()) this.ui.renderGhostText(this.field, fontRenderer, this.session.getSnapshot());
    }

    public void drawSyntaxHighlight(FontRenderer fontRenderer)
    {
        if (isEnabled()) this.ui.renderSyntaxHighlight(this.field, fontRenderer, this.session.getSnapshot());
    }

    public void renderOverlay(FontRenderer fontRenderer, int mouseX, int mouseY)
    {
        if (isEnabled()) this.ui.renderOverlay(this.field, fontRenderer, this.session.getSnapshot(), mouseX, mouseY);
    }

    private void applyEdit(CommandCompletionSession.TextEdit edit)
    {
        // setText notifies the responder before the final cursor position is installed.
        resetPrefixHistory();
        this.applyingEdit = true;
        try
        {
            this.field.setText(edit.newText());
            this.field.setCursorPosition(edit.newCursor());
            this.onTextMutated.run();
        }
        finally
        {
            this.applyingEdit = false;
        }
        if (edit.closedMenu())
            this.session.finishEdit(this.field.getText(), this.field.getCursorPosition());
        else
            this.session.updateInput(this.field.getText(), this.field.getCursorPosition(), true);
    }

    private boolean tryPrefixHistoryStep(int delta)
    {
        String text = this.field.getText();
        if (text.isEmpty() || (!this.session.isCommandBlockMode() && !text.startsWith("/")))
        {
            return false;
        }
        if (this.historySearchPrefix == null)
        {
            this.historySearchPrefix = text;
            this.historyPrefixIndex = -1;
        }
        int nextIdx = this.historyPrefixIndex + delta;
        if (nextIdx < 0)
        {
            String original = this.historySearchPrefix;
            resetPrefixHistory();
            applyHistoryText(original);
            return true;
        }
        String match = CommandHistory.getInstance().findPrefixMatch(
                this.historySearchPrefix,
                nextIdx,
                this.session.isCommandBlockMode()
        );
        if (match == null)
        {
            return false;
        }
        this.historyPrefixIndex = nextIdx;
        applyHistoryText(match);
        return true;
    }

    private void applyHistoryText(String text)
    {
        this.applyingEdit = true;
        try
        {
            this.field.setText(text);
            this.field.setCursorPositionEnd();
            this.onTextMutated.run();
        }
        finally
        {
            this.applyingEdit = false;
        }
        this.refresh();
    }

    private static boolean isGhostAcceptEnabled()
    {
        return ForgeEarlyConfig.commandGhostText;
    }

    private void resetPrefixHistory()
    {
        this.historySearchPrefix = null;
        this.historyPrefixIndex = -1;
    }
}
