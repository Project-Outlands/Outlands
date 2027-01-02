package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.suggestion.Suggestion;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.List;

/**
 * Immutable, UI-agnostic snapshot produced by {@link CommandCompletionSession}.
 * Third-party mods implementing custom command completion UIs consume this snapshot directly.
 */
@SideOnly(Side.CLIENT)
public record CompletionSnapshot(
        String rawInput,
        int cursor,
        boolean commandMode,
        boolean historySearchMode,
        String historyQuery,
        List<HighlightSpan> highlightSpans,
        @Nullable String errorMessage,
        int errorPosition,
        List<String> usageHints,
        List<Suggestion> suggestions,
        int selectedIndex,
        @Nullable String ghostSuffix,
        boolean ghostFromHistory
)
{
    public CompletionSnapshot
    {
        highlightSpans = List.copyOf(highlightSpans);
        usageHints = List.copyOf(usageHints);
        suggestions = List.copyOf(suggestions);
    }

    public static CompletionSnapshot empty(String rawInput, int cursor)
    {
        return new CompletionSnapshot(
                rawInput,
                cursor,
                false,
                false,
                "",
                Collections.emptyList(),
                null,
                -1,
                Collections.emptyList(),
                Collections.emptyList(),
                -1,
                null,
                false
        );
    }

    public boolean hasSuggestions()
    {
        return !this.suggestions.isEmpty();
    }

    @Nullable
    public Suggestion selectedSuggestion()
    {
        if (this.selectedIndex >= 0 && this.selectedIndex < this.suggestions.size())
        {
            return this.suggestions.get(this.selectedIndex);
        }
        return null;
    }

    @Nullable
    public Suggestion activeOrFirstSuggestion()
    {
        Suggestion selected = selectedSuggestion();
        if (selected != null)
        {
            return selected;
        }
        return this.suggestions.isEmpty() ? null : this.suggestions.get(0);
    }

    public record HighlightSpan(int start, int end, SpanKind kind, int argDepth) {}

    public enum SpanKind
    {
        SLASH,
        COMMAND_VALID,
        COMMAND_INVALID,
        LITERAL,
        ARGUMENT,
        ERROR,
        PLAIN
    }
}
