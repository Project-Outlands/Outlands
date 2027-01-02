package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.Message;
import com.mojang.brigadier.suggestion.Suggestion;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiTextField;
import net.minecraftforge.common.ForgeEarlyConfig;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Default Zsh-inspired command completion UI renderer:
 * <ul>
 *   <li>AST-based syntax highlighting (valid/invalid command, literals, typed arguments, errors)</li>
 *   <li>Inline ghost autosuggestion (history predictions + completion suffix)</li>
 *   <li>Upward-growing suggestion menu with right-aligned description column (zsh {@code describe} style)</li>
 *   <li>{@code Ctrl+R} reverse-i-search header bar</li>
 *   <li>Error message & Smart Usage signature bar when no suggestions are open</li>
 * </ul>
 */
@SideOnly(Side.CLIENT)
public class DefaultCommandCompletionUi implements ICommandCompletionUi
{
    private static final int MAX_VISIBLE = 10;
    private static final int ENTRY_HEIGHT_NORMAL = 12;
    private static final int ENTRY_HEIGHT_COMPACT = 10;
    private static final int PADDING_X = 4;
    private static final int TOOLTIP_GAP = 10;

    private static int entryHeight()
    {
        return ForgeEarlyConfig.commandSuggestionStyle == ForgeEarlyConfig.SuggestionStyle.COMPACT
                ? ENTRY_HEIGHT_COMPACT
                : ENTRY_HEIGHT_NORMAL;
    }

    private static boolean showTooltips()
    {
        return ForgeEarlyConfig.commandSuggestionStyle == ForgeEarlyConfig.SuggestionStyle.MODERN;
    }

    private static boolean showHighlightBars()
    {
        return ForgeEarlyConfig.commandSuggestionStyle != ForgeEarlyConfig.SuggestionStyle.CLASSIC;
    }

    private static final int COLOR_SLASH = 0xAAAAAA;
    private static final int COLOR_CMD_VALID = 0x55FF55;
    private static final int COLOR_CMD_INVALID = 0xFF5555;
    private static final int COLOR_LITERAL = 0x55FFFF;
    private static final int COLOR_ERROR = 0xFF5555;
    private static final int COLOR_PLAIN = 0xE0E0E0;
    private static final int[] ARG_COLORS = {
            0xFFAA00, // Gold
            0xFFFF55, // Yellow
            0x55FFAA, // Mint
            0x55AAFF, // Sky
            0xCC88FF, // Lavender
            0xFF77FF, // Pink
    };

    private int scrollOffset = 0;

    private static int textOriginX(GuiTextField f)
    {
        return f.getEnableBackgroundDrawing() ? f.x + 4 : f.x;
    }

    private static int textOriginY(GuiTextField f)
    {
        return f.getEnableBackgroundDrawing() ? f.y + (f.height - 8) / 2 : f.y;
    }

    @Override
    public void renderGhostText(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot)
    {
        if (!ForgeEarlyConfig.commandCompletion
                || !ForgeEarlyConfig.commandGhostText
                || ForgeEarlyConfig.commandGhostTextMode == ForgeEarlyConfig.GhostTextMode.OFF)
        {
            return;
        }
        String suffix = snapshot.ghostSuffix();
        if (suffix == null || suffix.isEmpty())
        {
            return;
        }
        int cursorPos = field.getCursorPosition();
        String text = field.getText();
        if (cursorPos != text.length())
        {
            return;
        }
        int lineScrollOffset = field.getLineScrollOffset();
        if (cursorPos < lineScrollOffset)
        {
            return;
        }
        int ghostX = textOriginX(field) + fontRenderer.getStringWidth(text.substring(lineScrollOffset, cursorPos));
        int fieldRight = textOriginX(field) + field.getWidth();
        if (ghostX >= fieldRight)
        {
            return;
        }
        String clipped = suffix;
        while (clipped.length() > 1 && ghostX + fontRenderer.getStringWidth(clipped) > fieldRight)
        {
            clipped = clipped.substring(0, clipped.length() - 1);
        }
        int color = snapshot.ghostFromHistory() ? 0xFF7A8B99 : 0xFF808080;
        fontRenderer.drawString(clipped, ghostX, textOriginY(field), color);
    }

    @Override
    public void renderSyntaxHighlight(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot)
    {
        if (!ForgeEarlyConfig.commandCompletion || snapshot.highlightSpans().isEmpty())
        {
            return;
        }
        String text = field.getText();
        int lineScroll = field.getLineScrollOffset();
        if (text.isEmpty() || lineScroll >= text.length())
        {
            return;
        }
        int originX = textOriginX(field);
        int originY = textOriginY(field);
        int fieldRight = originX + field.getWidth();

        for (CompletionSnapshot.HighlightSpan span : snapshot.highlightSpans())
        {
            int start = Math.max(span.start(), lineScroll);
            int end = Math.min(span.end(), text.length());
            if (start >= end)
            {
                continue;
            }
            int x = originX + fontRenderer.getStringWidth(text.substring(lineScroll, start));
            if (x >= fieldRight)
            {
                break;
            }
            String piece = text.substring(start, end);
            String trimmed = fontRenderer.trimStringToWidth(piece, fieldRight - x);
            if (!trimmed.isEmpty())
            {
                fontRenderer.drawStringWithShadow(trimmed, x, originY, colorForSpan(span));
            }
        }
    }

    @Override
    public void renderOverlay(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot, int mouseX, int mouseY)
    {
        if (!ForgeEarlyConfig.commandCompletion)
        {
            return;
        }
        if (snapshot.hasSuggestions())
        {
            clampScroll(field, snapshot);
            Geometry g = computeGeometry(field, fontRenderer, snapshot);

            // Optional Ctrl+R history search header above the dropdown
            int rowH = entryHeight();
            if (snapshot.historySearchMode())
            {
                String header = "(reverse-i-search) '" + snapshot.historyQuery() + "'";
                int headerW = Math.max(g.width, fontRenderer.getStringWidth(header) + PADDING_X * 2);
                int headerY = Math.max(0, g.topY - rowH);
                Gui.drawRect(g.x, headerY, g.x + headerW, headerY + rowH, 0xD0182230);
                fontRenderer.drawStringWithShadow(header, g.x + PADDING_X, headerY + (rowH - 8) / 2, 0xFF55FFFF);
            }

            // Main dropdown background
            Gui.drawRect(g.x, g.topY, g.x + g.width, g.topY + g.height, panelBgColor(0x000000));

            List<Suggestion> list = snapshot.suggestions();
            boolean drawBars = showHighlightBars();
            boolean drawTips = showTooltips();
            int textOffsetY = (rowH - 8) / 2;
            for (int i = 0; i < g.visibleCount; i++)
            {
                int idx = i + this.scrollOffset;
                Suggestion s = list.get(idx);
                // Index 0 sits nearest the input field (grows upward)
                int entryY = g.topY + (g.visibleCount - 1 - i) * rowH;
                boolean selected = idx == snapshot.selectedIndex();
                boolean hovered = mouseX >= g.x && mouseX < g.x + g.width
                        && mouseY >= entryY && mouseY < entryY + rowH;

                if (drawBars)
                {
                    if (selected)
                    {
                        Gui.drawRect(g.x, entryY, g.x + g.width, entryY + rowH, 0x504488FF);
                    }
                    else if (hovered)
                    {
                        Gui.drawRect(g.x, entryY, g.x + g.width, entryY + rowH, 0x30FFFFFF);
                    }
                }

                int textColor = (selected || hovered) ? 0xFFFF55 : 0xFFFFFF;
                fontRenderer.drawStringWithShadow(s.getText(), g.x + PADDING_X, entryY + textOffsetY, textColor);

                // Zsh describe-style right-aligned tooltip column (MODERN preset)
                if (drawTips)
                {
                    Message tip = s.getTooltip();
                    if (tip != null)
                    {
                        String tipText = tip.getString();
                        if (tipText != null && !tipText.isEmpty())
                        {
                            int tipW = fontRenderer.getStringWidth(tipText);
                            int textEnd = g.x + PADDING_X + fontRenderer.getStringWidth(s.getText()) + TOOLTIP_GAP;
                            int tipX = Math.max(textEnd, g.x + g.width - PADDING_X - tipW);
                            if (tipX + 8 < g.x + g.width)
                            {
                                String clippedTip = fontRenderer.trimStringToWidth(tipText, (g.x + g.width - PADDING_X) - tipX);
                                fontRenderer.drawStringWithShadow(clippedTip, tipX, entryY + textOffsetY, 0xFF99AABB);
                            }
                        }
                    }
                }
            }

            // Scrollbar
            if (list.size() > g.visibleCount)
            {
                int barX = g.x + g.width;
                int thumbHeight = Math.max(rowH, g.height * g.visibleCount / list.size());
                int maxScroll = list.size() - g.visibleCount;
                int thumbY = g.topY + g.height - thumbHeight - this.scrollOffset * (g.height - thumbHeight) / maxScroll;
                Gui.drawRect(barX, g.topY, barX + 2, g.topY + g.height, 0xFF333333);
                Gui.drawRect(barX, thumbY, barX + 2, thumbY + thumbHeight, 0xFFAAAAAA);
            }
            return;
        }

        // No dropdown open: render error banner or smart usage hints above input
        if (snapshot.errorMessage() != null && !snapshot.errorMessage().isEmpty())
        {
            renderStatusBar(field, fontRenderer, snapshot.errorMessage(), 0xFFFF5555, panelBgColor(0x2A0A0A));
        }
        else if (!snapshot.usageHints().isEmpty())
        {
            String joined = String.join("  |  ", snapshot.usageHints());
            renderStatusBar(field, fontRenderer, joined, 0xFFAAAAAA, panelBgColor(0x000000));
        }
    }

    private void renderStatusBar(GuiTextField field, FontRenderer fontRenderer, String message, int textColor, int bgColor)
    {
        int maxW = Math.max(60, field.width);
        String clipped = fontRenderer.trimStringToWidth(message, maxW - PADDING_X * 2);
        int width = Math.min(maxW, fontRenderer.getStringWidth(clipped) + PADDING_X * 2);
        int x = field.x;
        int rowH = entryHeight();
        int y = Math.max(0, field.y - rowH - 2);
        Gui.drawRect(x, y, x + width, y + rowH, bgColor);
        fontRenderer.drawStringWithShadow(clipped, x + PADDING_X, y + (rowH - 8) / 2, textColor);
    }

    @Override
    public boolean handleMouseWheel(GuiTextField field, CompletionSnapshot snapshot, int mouseX, int mouseY, int wheelDelta)
    {
        if (!ForgeEarlyConfig.commandCompletion || !snapshot.hasSuggestions())
        {
            return false;
        }
        FontRenderer fr = Minecraft.getMinecraft().fontRenderer;
        Geometry g = computeGeometry(field, fr, snapshot);
        if (mouseX < g.x || mouseX >= g.x + g.width || mouseY < g.topY || mouseY >= g.topY + g.height)
        {
            return false;
        }
        int maxVisible = maxVisibleRows(field);
        if (snapshot.suggestions().size() <= maxVisible)
        {
            return true;
        }
        int maxOffset = snapshot.suggestions().size() - maxVisible;
        this.scrollOffset = Math.clamp(this.scrollOffset + (wheelDelta > 0 ? 1 : -1), 0, maxOffset);
        return true;
    }

    @Override
    @Nullable
    public CommandCompletionSession.TextEdit handleMouseClick(
            GuiTextField field,
            CommandCompletionSession session,
            CompletionSnapshot snapshot,
            int mouseX,
            int mouseY,
            int mouseButton
    )
    {
        if (mouseButton != 0 || !ForgeEarlyConfig.commandCompletion || !snapshot.hasSuggestions())
        {
            return null;
        }
        FontRenderer fr = Minecraft.getMinecraft().fontRenderer;
        Geometry g = computeGeometry(field, fr, snapshot);
        if (mouseX < g.x || mouseX >= g.x + g.width || mouseY < g.topY || mouseY >= g.topY + g.height)
        {
            return null;
        }
        int rowH = entryHeight();
        for (int i = 0; i < g.visibleCount; i++)
        {
            int entryY = g.topY + (g.visibleCount - 1 - i) * rowH;
            if (mouseY >= entryY && mouseY < entryY + rowH)
            {
                int idx = i + this.scrollOffset;
                if (idx >= 0 && idx < snapshot.suggestions().size())
                {
                    return session.buildApplyEdit(snapshot.suggestions().get(idx), true);
                }
            }
        }
        return null;
    }

    private void clampScroll(GuiTextField field, CompletionSnapshot snapshot)
    {
        int maxVisible = maxVisibleRows(field);
        int size = snapshot.suggestions().size();
        int maxOffset = Math.max(0, size - maxVisible);
        if (this.scrollOffset > maxOffset)
        {
            this.scrollOffset = maxOffset;
        }
        int sel = snapshot.selectedIndex();
        if (sel < 0)
        {
            return;
        }
        if (sel < this.scrollOffset)
        {
            this.scrollOffset = sel;
        }
        else if (sel >= this.scrollOffset + maxVisible)
        {
            this.scrollOffset = sel - maxVisible + 1;
        }
    }

    private int maxVisibleRows(GuiTextField field)
    {
        int spaceAbove = field.y - 16;
        int configured = Math.clamp(ForgeEarlyConfig.commandMaxVisibleSuggestions, 3, 20);
        return Math.max(1, Math.min(configured, spaceAbove / entryHeight()));
    }

    private static int panelBgColor(int rgb)
    {
        int alpha = Math.clamp(ForgeEarlyConfig.commandSuggestionOpacity, 0, 100) * 255 / 100;
        return (alpha << 24) | (rgb & 0x00FFFFFF);
    }

    private Geometry computeGeometry(GuiTextField field, FontRenderer fontRenderer, CompletionSnapshot snapshot)
    {
        List<Suggestion> list = snapshot.suggestions();
        int rowH = entryHeight();
        int visibleCount = Math.min(maxVisibleRows(field), list.size());
        int height = visibleCount * rowH;
        int topY = Math.max(0, field.y - height - 2);

        boolean drawTips = showTooltips();
        int maxRowWidth = 0;
        for (Suggestion s : list)
        {
            int w = fontRenderer.getStringWidth(s.getText());
            if (drawTips)
            {
                Message tip = s.getTooltip();
                if (tip != null && tip.getString() != null && !tip.getString().isEmpty())
                {
                    w += TOOLTIP_GAP + fontRenderer.getStringWidth(tip.getString());
                }
            }
            if (w > maxRowWidth)
            {
                maxRowWidth = w;
            }
        }
        int width = Math.min(maxRowWidth + PADDING_X * 2, field.width);

        // Anchor left edge to the Brigadier replacement range start
        String text = field.getText();
        int lineScroll = field.getLineScrollOffset();
        int anchorChar = list.isEmpty() ? field.getCursorPosition() : list.get(0).getRange().getStart();
        int start = Math.min(Math.max(anchorChar, lineScroll), text.length());
        int x = textOriginX(field) + fontRenderer.getStringWidth(text.substring(lineScroll, start)) - PADDING_X;
        int fieldRight = field.x + field.width;
        if (x + width > fieldRight)
        {
            x = fieldRight - width;
        }
        if (x < field.x)
        {
            x = field.x;
        }
        return new Geometry(x, topY, width, height, visibleCount);
    }

    private static int colorForSpan(CompletionSnapshot.HighlightSpan span)
    {
        return switch (span.kind())
        {
            case SLASH -> COLOR_SLASH;
            case COMMAND_VALID -> COLOR_CMD_VALID;
            case COMMAND_INVALID -> COLOR_CMD_INVALID;
            case LITERAL -> COLOR_LITERAL;
            case ARGUMENT -> ARG_COLORS[span.argDepth() % ARG_COLORS.length];
            case ERROR -> COLOR_ERROR;
            case PLAIN -> COLOR_PLAIN;
        };
    }

    private record Geometry(int x, int topY, int width, int height, int visibleCount) {}
}
