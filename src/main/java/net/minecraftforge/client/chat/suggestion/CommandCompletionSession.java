package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.client.Minecraft;
import net.minecraft.network.play.client.CPacketTabComplete;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.common.ForgeEarlyConfig;
import net.minecraftforge.common.command.BrigadierCommandManager;
import net.minecraftforge.common.command.ICommandCompletionProvider;
import net.minecraftforge.common.command.ISuggestionProvider;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Headless, UI-agnostic command completion session engine.
 *
 * <p>Manages local Brigadier parsing, AST syntax highlighting spans, error & smart usage extraction,
 * zsh-style fuzzy + frecency ranking, inline autosuggestion ghost text, {@code Ctrl+R} history search,
 * and automatic fallback to legacy 1.12.2 {@code CPacketTabComplete} on non-Outlands servers.</p>
 *
 * <p>Custom completion UI mods can instantiate or observe this class directly via
 * {@link #getSnapshot()} and {@link #addListener(Consumer)} without reimplementing parsing or networking.</p>
 */
@SideOnly(Side.CLIENT)
public class CommandCompletionSession
{
    private static final int MAX_USAGE_HINTS = 4;
    private static final int MAX_HISTORY_RESULTS = 10;

    private final boolean commandBlockMode;
    private final java.util.function.Supplier<BlockPos> targetPosSupplier;
    private final List<Consumer<CompletionSnapshot>> listeners = new ArrayList<>();

    private String rawInput = "";
    private int cursor = 0;
    private boolean visible = false;
    private boolean historySearchMode = false;
    private String historyQuery = "";
    @Nullable
    private String savedDraftText;
    private int savedDraftCursor = 0;

    private List<CompletionSnapshot.HighlightSpan> highlightSpans = Collections.emptyList();
    @Nullable
    private String errorMessage;
    private int errorPosition = -1;
    private List<String> usageHints = Collections.emptyList();
    private List<Suggestion> suggestions = Collections.emptyList();
    private int selectedIndex = -1;
    @Nullable
    private String ghostSuffix;
    private boolean ghostFromHistory = false;

    private int generation = 0;
    private String lastLegacyPrefix = "";
    private CompletionSnapshot cachedSnapshot = CompletionSnapshot.empty("", 0);

    public CommandCompletionSession(boolean commandBlockMode, java.util.function.Supplier<BlockPos> targetPosSupplier)
    {
        this.commandBlockMode = commandBlockMode;
        this.targetPosSupplier = targetPosSupplier;
        ClientCommandManager.getInstance().ensureConnectionSynced();

    }

    public void addListener(Consumer<CompletionSnapshot> listener)
    {
        if (listener != null)
        {
            this.listeners.add(listener);
        }
    }

    public void removeListener(Consumer<CompletionSnapshot> listener)
    {
        this.listeners.remove(listener);
    }

    public CompletionSnapshot getSnapshot()
    {
        return this.cachedSnapshot;
    }

    public boolean isCommandBlockMode()
    {
        return this.commandBlockMode;
    }

    public boolean isVisible()
    {
        return this.visible && !this.suggestions.isEmpty();
    }

    public boolean isHistorySearchMode()
    {
        return this.historySearchMode;
    }

    void finishEdit(String text, int cursor)
    {
        this.rawInput = text;
        this.cursor = cursor;
        this.highlightSpans = Collections.emptyList();
        hide();
    }

    public void hide()
    {
        ++this.generation;
        this.errorMessage = null;
        this.errorPosition = -1;
        this.usageHints = Collections.emptyList();
        this.ghostFromHistory = false;
        this.ghostSuffix = null;
        this.visible = false;
        this.historySearchMode = false;
        this.historyQuery = "";
        this.savedDraftText = null;
        this.savedDraftCursor = 0;
        this.suggestions = Collections.emptyList();
        this.selectedIndex = -1;
        this.lastLegacyPrefix = "";
        publishSnapshot();
    }

    /**
     * Toggles zsh {@code Ctrl+R} reverse incremental history search.
     * When cancelling an active search, returns a {@link TextEdit} restoring the original draft.
     */
    @Nullable
    public TextEdit toggleHistorySearch()
    {
        if (this.historySearchMode)
        {
            return cancelHistorySearch();
        }
        this.savedDraftText = this.rawInput;
        this.savedDraftCursor = this.cursor;
        ++this.generation;
        this.historySearchMode = true;
        this.historyQuery = this.rawInput.startsWith("/") ? this.rawInput.substring(1) : this.rawInput;
        refreshHistorySearch();
        return null;
    }

    /**
     * Exits {@code Ctrl+R} history search and restores the input draft saved before entering search mode.
     */
    @Nullable
    public TextEdit cancelHistorySearch()
    {
        if (!this.historySearchMode)
        {
            return null;
        }
        String draft = this.savedDraftText;
        int draftCursor = this.savedDraftCursor;
        hide();
        if (draft != null)
        {
            return new TextEdit(draft, Math.max(0, Math.min(draft.length(), draftCursor)), true);
        }
        return null;
    }

    public void updateHistoryQuery(String query)
    {
        this.historyQuery = query != null ? query : "";
        if (this.historySearchMode)
        {
            refreshHistorySearch();
        }
    }

    private void refreshHistorySearch()
    {
        List<CommandHistory.HistoryEntry> matches = CommandHistory.getInstance().search(this.historyQuery, MAX_HISTORY_RESULTS);
        StringRange fullRange = StringRange.between(0, this.rawInput.length());
        List<Suggestion> list = new ArrayList<>(matches.size());
        for (CommandHistory.HistoryEntry entry : matches)
        {
            String text = (this.commandBlockMode && !this.rawInput.startsWith("/") && entry.command().startsWith("/"))
                    ? entry.command().substring(1)
                    : entry.command();
            String tip = entry.useCount() > 1 ? "history (x" + entry.useCount() + ")" : "history";
            list.add(new Suggestion(fullRange, text, new LiteralMessage(tip)));
        }
        this.suggestions = list;
        this.selectedIndex = list.isEmpty() ? -1 : 0;
        this.visible = !list.isEmpty();
        this.errorMessage = null;
        this.usageHints = Collections.emptyList();
        this.ghostSuffix = null;
        this.ghostFromHistory = false;
        publishSnapshot();
    }

    /**
     * Updates the current input text and cursor, synchronously recomputing AST highlights,
     * errors, usage hints, and inline ghost text, and asynchronously resolving suggestions.
     */
    public void updateInput(String text, int cursorPos, boolean forceRefresh)
    {
        String safeText = text != null ? text : "";
        int safeCursor = Math.max(0, Math.min(safeText.length(), cursorPos));

        if (this.historySearchMode)
        {
            this.rawInput = safeText;
            this.cursor = safeCursor;
            this.historyQuery = safeText.startsWith("/") ? safeText.substring(1) : safeText;
            refreshHistorySearch();
            return;
        }

        if (!forceRefresh && safeText.equals(this.rawInput) && safeCursor == this.cursor)
        {
            return;
        }

        this.rawInput = safeText;
        this.cursor = safeCursor;
        int currentGen = ++this.generation;

        boolean isCommand = !safeText.isEmpty() && (this.commandBlockMode || safeText.startsWith("/"));
        if (!isCommand)
        {
            this.highlightSpans = Collections.emptyList();
            this.errorMessage = null;
            this.errorPosition = -1;
            this.usageHints = Collections.emptyList();
            this.suggestions = Collections.emptyList();
            this.selectedIndex = -1;
            this.visible = false;
            this.lastLegacyPrefix = "";
            this.ghostSuffix = null;
            this.ghostFromHistory = false;
            publishSnapshot();
            return;
        }

        boolean hasSlash = safeText.startsWith("/");
        int offset = hasSlash ? 1 : 0;
        String body = hasSlash ? safeText.substring(1) : safeText;
        int bodyCursor = Math.max(0, safeCursor - offset);

        ClientCommandManager manager = ClientCommandManager.getInstance();
        CommandDispatcher<ISuggestionProvider> dispatcher = manager.getMergedDispatcher();
        List<ICommandCompletionProvider> clientProviders = List.copyOf(manager.getClientProviders());
        BlockPos targetPos = this.targetPosSupplier.get();
        ISuggestionProvider provider = manager.createSuggestionProvider(targetPos);

        ParseResults<ISuggestionProvider> parse = dispatcher.parse(body, provider);

        // 1. Build AST highlight spans, error message, and smart usage hints synchronously
        this.highlightSpans = buildHighlightSpans(safeText, offset, parse);
        extractErrorsAndUsage(dispatcher, parse, provider, offset, bodyCursor);

        // 2. Compute zsh-style history autosuggestion when cursor is at end
        computeHistoryGhost(safeText, safeCursor);

        // 3. Request Brigadier suggestions (local 0ms or async ASK_SERVER)
        CompletableFuture<Suggestions> future = dispatcher.getCompletionSuggestions(parse, bodyCursor);

        // Also trigger legacy ClientCommandHandler / CPacketTabComplete on non-Outlands servers
        String prefixUpToCursor = safeText.substring(0, safeCursor);
        if (!manager.isServerProtocolActive() && !prefixUpToCursor.equals(this.lastLegacyPrefix))
        {
            this.lastLegacyPrefix = prefixUpToCursor;
            if (hasSlash)
            {
                try {
                    ClientCommandHandler.instance.autoComplete(prefixUpToCursor);
                } catch (RuntimeException | LinkageError failure) {
                    ClientCommandHandler.instance.latestAutoComplete = null;
                    org.apache.logging.log4j.LogManager.getLogger("Outlands Commands").debug("Legacy completion failed", failure);
                }
            }
            if (!prefixUpToCursor.isEmpty())
            {
                manager.scheduleLegacyTabComplete(prefixUpToCursor, targetPos, this.commandBlockMode);
            }
        }

        publishSnapshot();

        future.thenCompose(rawSuggestions -> applyResolvedSuggestions(
                rawSuggestions, offset, body, bodyCursor, provider, clientProviders, currentGen, safeText, safeCursor))
                .whenComplete((unused, failure) -> Minecraft.getMinecraft().addScheduledTask(() -> {
                    if (currentGen != this.generation) return;
                    if (failure != null)
                    {
                        org.apache.logging.log4j.LogManager.getLogger("Outlands Commands")
                                .debug("Command suggestions failed", failure);
                    }
                }));
    }

    /**
     * Entrypoint for legacy 1.12.2 {@code SPacketTabComplete} responses when connected to a
     * non-Outlands server.
     */
    public void onLegacyServerCompletions(String... serverCompletions)
    {
        if (this.historySearchMode)
        {
            return;
        }
        ClientCommandManager manager = ClientCommandManager.getInstance();
        boolean isRootToken = this.rawInput.isEmpty()
                || (this.rawInput.startsWith("/") && !this.rawInput.contains(" "));
        if (isRootToken)
        {
            for (String s : serverCompletions)
            {
                manager.recordKnownLegacyCommand(s);
            }
        }
        if (manager.isServerProtocolActive())
        {
            return;
        }
        String currentPrefix = this.rawInput.substring(0, this.cursor);
        if (!currentPrefix.equals(this.lastLegacyPrefix))
        {
            return;
        }
        if (this.rawInput.isEmpty() || (!this.commandBlockMode && !this.rawInput.startsWith("/")))
        {
            return;
        }

        // Only merge legacy replies if Brigadier didn't already yield richer local completions
        List<String> combined = new ArrayList<>();
        String[] clientComplete = ClientCommandHandler.instance.latestAutoComplete;
        if (clientComplete != null)
        {
            for (String s : clientComplete)
            {
                if (s != null && !s.isEmpty())
                {
                    combined.add(TextFormatting.getTextWithoutFormattingCodes(s));
                }
            }
        }
        for (String s : serverCompletions)
        {
            if (s != null && !s.isEmpty())
            {
                String clean = TextFormatting.getTextWithoutFormattingCodes(s);
                if (!combined.contains(clean))
                {
                    combined.add(clean);
                }
            }
        }
        if (combined.isEmpty())
        {
            return;
        }

        int tokenStart = findTokenStart(this.rawInput, this.cursor);
        int tokenEnd = findTokenEnd(this.rawInput, this.cursor);
        StringRange range = StringRange.between(tokenStart, tokenEnd);
        String typed = this.rawInput.substring(tokenStart, this.cursor);

        Map<String, Suggestion> merged = new LinkedHashMap<>();
        for (Suggestion existing : this.suggestions)
        {
            merged.put(existing.getText().toLowerCase(Locale.ROOT), existing);
        }
        for (String item : combined)
        {
            String adjusted = (tokenStart == 0 && !this.commandBlockMode && !item.startsWith("/"))
                    ? "/" + item
                    : item;
            if (tokenStart > 0 && adjusted.startsWith("/") && !typed.startsWith("/"))
            {
                adjusted = adjusted.substring(1);
            }
            if (ISuggestionProvider.matchesSmart(typed, adjusted))
            {
                merged.putIfAbsent(adjusted.toLowerCase(Locale.ROOT), new Suggestion(range, adjusted));
            }
        }
        finishSuggestionsList(new ArrayList<>(merged.values()), typed);
    }

    public void selectNext()
    {
        if (!isVisible())
        {
            return;
        }
        this.selectedIndex = (this.selectedIndex + 1) % this.suggestions.size();
        refreshGhostFromSelection();
        publishSnapshot();
    }

    public void selectPrev()
    {
        if (!isVisible())
        {
            return;
        }
        this.selectedIndex = this.selectedIndex <= 0 ? this.suggestions.size() - 1 : this.selectedIndex - 1;
        refreshGhostFromSelection();
        publishSnapshot();
    }

    /** Moves the selection by a UI page without wrapping at the list boundaries. */
    public void moveSelection(int delta)
    {
        if (!isVisible() || delta == 0)
        {
            return;
        }
        int target = this.selectedIndex < 0
                ? (delta > 0 ? delta - 1 : 0)
                : this.selectedIndex + delta;
        setSelectedIndex(Math.clamp(target, 0, this.suggestions.size() - 1));
    }

    public void selectFirst()
    {
        if (isVisible())
        {
            setSelectedIndex(0);
        }
    }

    public void selectLast()
    {
        if (isVisible())
        {
            setSelectedIndex(this.suggestions.size() - 1);
        }
    }

    public void setSelectedIndex(int index)
    {
        if (index >= -1 && index < this.suggestions.size())
        {
            this.selectedIndex = index;
            refreshGhostFromSelection();
            publishSnapshot();
        }
    }

    /**
     * Computes the text edit for Zsh-style {@code Tab}:
     * <ol>
     *   <li>If an item is explicitly selected or only 1 candidate exists, applies it directly.</li>
     *   <li>If multiple candidates share a longer common prefix (LCP), expands to the LCP without closing the menu.</li>
     *   <li>Otherwise cycles selection to the next candidate (menu-select).</li>
     * </ol>
     */
    @Nullable
    public TextEdit computeTabAction(boolean shiftHeld)
    {
        if (!isVisible())
        {
            return null;
        }
        if (this.suggestions.size() == 1)
        {
            return buildApplyEdit(this.suggestions.get(0), true);
        }
        if (this.selectedIndex >= 0)
        {
            if (shiftHeld)
            {
                selectPrev();
            }
            else
            {
                selectNext();
            }
            return null;
        }
        // Try Longest Common Prefix expansion first (zsh AUTO_MENU style)
        String lcp = longestCommonPrefix(this.suggestions);
        StringRange range = this.suggestions.get(0).getRange();
        int safeStart = Math.max(0, Math.min(this.rawInput.length(), range.getStart()));
        int safeEnd = Math.max(safeStart, Math.min(this.rawInput.length(), this.cursor));
        String currentTyped = this.rawInput.substring(safeStart, safeEnd);
        if (lcp.length() > currentTyped.length() && lcp.toLowerCase(Locale.ROOT).startsWith(currentTyped.toLowerCase(Locale.ROOT)))
        {
            String newText = this.rawInput.substring(0, safeStart) + lcp + this.rawInput.substring(safeEnd);
            int newCursor = safeStart + lcp.length();
            return new TextEdit(newText, newCursor, false);
        }
        // No longer common prefix: enter menu selection
        if (shiftHeld)
        {
            selectPrev();
        }
        else
        {
            selectNext();
        }
        return null;
    }

    /**
     * Applies a specific suggestion using its exact Brigadier {@link StringRange}.
     */
    public TextEdit buildApplyEdit(Suggestion suggestion, boolean closeAfter)
    {
        StringRange range = suggestion.getRange();
        int start = Math.max(0, Math.min(this.rawInput.length(), range.getStart()));
        int end = Math.max(start, Math.min(this.rawInput.length(), Math.max(range.getEnd(), this.cursor)));
        String replacement = suggestion.getText();
        String newText = this.rawInput.substring(0, start) + replacement + this.rawInput.substring(end);
        int newCursor = start + replacement.length();
        if (closeAfter)
        {
            hide();
        }
        return new TextEdit(newText, newCursor, closeAfter);
    }

    /**
     * Zsh {@code →} at end-of-line: accepts full inline ghost autosuggestion.
     */
    @Nullable
    public TextEdit acceptGhostSuggestion()
    {
        if (this.ghostSuffix == null || this.ghostSuffix.isEmpty() || this.cursor != this.rawInput.length())
        {
            return null;
        }
        String newText = this.rawInput + this.ghostSuffix;
        return new TextEdit(newText, newText.length(), false);
    }

    /**
     * Zsh {@code Ctrl+→} at end-of-line: accepts the next word of the inline ghost autosuggestion.
     */
    @Nullable
    public TextEdit acceptGhostNextWord()
    {
        if (this.ghostSuffix == null || this.ghostSuffix.isEmpty() || this.cursor != this.rawInput.length())
        {
            return null;
        }
        int idx = 0;
        while (idx < this.ghostSuffix.length() && this.ghostSuffix.charAt(idx) == ' ')
        {
            idx++;
        }
        while (idx < this.ghostSuffix.length() && this.ghostSuffix.charAt(idx) != ' ')
        {
            idx++;
        }
        String chunk = this.ghostSuffix.substring(0, idx);
        if (chunk.isEmpty())
        {
            return null;
        }
        String newText = this.rawInput + chunk;
        return new TextEdit(newText, newText.length(), false);
    }

    private CompletableFuture<Void> applyResolvedSuggestions(
            Suggestions rawSuggestions,
            int offset,
            String body,
            int bodyCursor,
            ISuggestionProvider provider,
            List<ICommandCompletionProvider> clientProviders,
            int currentGen,
            String inputSnapshot,
            int cursorSnapshot
    )
    {
        // Shift Brigadier StringRange by leading '/' offset
        StringRange rawRange = rawSuggestions.getRange();
        StringRange shiftedRange = rawSuggestions.isEmpty()
                ? StringRange.between(Math.max(offset, inputSnapshot.lastIndexOf(' ', cursorSnapshot - 1) + 1), cursorSnapshot)
                : StringRange.between(rawRange.getStart() + offset, rawRange.getEnd() + offset);
        List<Suggestion> shifted = new ArrayList<>(rawSuggestions.getList().size());
        for (Suggestion s : rawSuggestions.getList())
        {
            StringRange sr = StringRange.between(s.getRange().getStart() + offset, s.getRange().getEnd() + offset);
            shifted.add(new Suggestion(sr, s.getText(), s.getTooltip()));
        }

        // Run asynchronous client providers in priority order before publishing the result.
        String cmdName = BrigadierCommandManager.extractCommandName(body);
        String upToCursor = body.substring(0, Math.min(bodyCursor, body.length()));
        int firstSpace = upToCursor.indexOf(' ');
        List<String> args = firstSpace < 0 ? List.of() : List.of(upToCursor.substring(firstSpace + 1).split(" ", -1));
        Suggestions initial = new Suggestions(shiftedRange, shifted);
        CompletableFuture<Suggestions> chain = CompletableFuture.completedFuture(initial);
        Executor client = task -> Minecraft.getMinecraft().addScheduledTask(task);
        for (ICommandCompletionProvider cp : clientProviders)
        {
            chain = chain.thenComposeAsync(current -> {
                var targets = cp.targetCommands();
                if (targets != null && !targets.isEmpty() && !targets.contains(cmdName))
                {
                    return CompletableFuture.completedFuture(current);
                }
                SuggestionsBuilder builder = new SuggestionsBuilder(inputSnapshot, shiftedRange.getStart());
                ICommandCompletionProvider.CompletionContext ctx = new ICommandCompletionProvider.CompletionContext(
                        cmdName, inputSnapshot, cursorSnapshot, args, null, provider, builder, current);
                CompletableFuture<Suggestions> provided = cp.suggest(ctx);
                if (provided == null) return CompletableFuture.completedFuture(current);
                return provided.thenApplyAsync(contributed -> {
                    if (contributed == null) return current;
                    return switch (cp.mode())
                    {
                        case REPLACE -> contributed.isEmpty() ? current : contributed;
                        case DECORATE -> contributed;
                        case APPEND -> BrigadierCommandManager.mergeSuggestions(inputSnapshot, current, contributed);
                    };
                }, client);
            }, client);
        }
        return chain.thenAcceptAsync(current -> {
            if (currentGen != this.generation || !inputSnapshot.equals(this.rawInput) || cursorSnapshot != this.cursor)
            {
                return;
            }
            int start = Math.min(cursorSnapshot, current.getList().isEmpty()
                    ? shiftedRange.getStart() : current.getList().get(0).getRange().getStart());
            String typed = inputSnapshot.substring(start, Math.min(cursorSnapshot, inputSnapshot.length()));
            finishSuggestionsList(new ArrayList<>(current.getList()), typed);
        }, client);
    }

    private void finishSuggestionsList(List<Suggestion> candidates, String typed)
    {
        // Zsh ranking: smart match score -> history frecency -> alphabetical
        CommandHistory history = CommandHistory.getInstance();
        candidates.sort(Comparator
                .comparingInt((Suggestion s) -> {
                    int score = ISuggestionProvider.matchScore(typed, s.getText());
                    return score < 0 ? 99 : score;
                })
                .thenComparing(Comparator.comparingInt((Suggestion s) -> history.frecencyBoost(s.getText())).reversed())
                .thenComparing(Suggestion::getText, String.CASE_INSENSITIVE_ORDER));

        // Don't pop up a lone suggestion that is already identically typed
        if (candidates.size() == 1 && candidates.get(0).getText().equalsIgnoreCase(typed))
        {
            this.suggestions = Collections.emptyList();
            this.selectedIndex = -1;
            this.visible = false;
        }
        else
        {
            this.suggestions = candidates;
            this.selectedIndex = -1;
            this.visible = !candidates.isEmpty();
        }
        refreshGhostFromSelection();
        publishSnapshot();
    }

    private void computeHistoryGhost(String safeText, int safeCursor)
    {
        if (!ForgeEarlyConfig.commandGhostText)
        {
            this.ghostSuffix = null;
            this.ghostFromHistory = false;
            return;
        }
        if (safeCursor == safeText.length() && safeText.length() >= 2)
        {
            String histSuffix = CommandHistory.getInstance().findAutosuggestionSuffix(safeText, this.commandBlockMode);
            if (histSuffix != null && !histSuffix.isEmpty())
            {
                this.ghostSuffix = histSuffix;
                this.ghostFromHistory = true;
                return;
            }
        }
        this.ghostSuffix = null;
        this.ghostFromHistory = false;
    }

    private void refreshGhostFromSelection()
    {
        if (this.cursor != this.rawInput.length())
        {
            this.ghostSuffix = null;
            this.ghostFromHistory = false;
            return;
        }
        // Keep history autosuggestion when no menu item is explicitly highlighted
        if (this.selectedIndex < 0 && this.ghostFromHistory && this.ghostSuffix != null)
        {
            return;
        }
        Suggestion active = this.selectedIndex >= 0 && this.selectedIndex < this.suggestions.size()
                ? this.suggestions.get(this.selectedIndex)
                : (this.suggestions.isEmpty() ? null : this.suggestions.get(0));
        if (active == null)
        {
            computeHistoryGhost(this.rawInput, this.cursor);
            return;
        }
        int start = Math.max(0, Math.min(this.rawInput.length(), active.getRange().getStart()));
        String typed = this.rawInput.substring(start, this.cursor);
        String text = active.getText();
        if (!typed.isEmpty() && text.toLowerCase(Locale.ROOT).startsWith(typed.toLowerCase(Locale.ROOT)) && text.length() > typed.length())
        {
            this.ghostSuffix = text.substring(typed.length());
            this.ghostFromHistory = false;
        }
        else if (typed.isEmpty() && !text.isEmpty())
        {
            this.ghostSuffix = text;
            this.ghostFromHistory = false;
        }
        else
        {
            computeHistoryGhost(this.rawInput, this.cursor);
        }
    }

    private List<CompletionSnapshot.HighlightSpan> buildHighlightSpans(
            String fullText,
            int offset,
            ParseResults<ISuggestionProvider> parse
    )
    {
        List<CompletionSnapshot.HighlightSpan> spans = new ArrayList<>();
        if (offset == 1 && !fullText.isEmpty())
        {
            spans.add(new CompletionSnapshot.HighlightSpan(0, 1, CompletionSnapshot.SpanKind.SLASH, 0));
        }

        CommandContextBuilder<ISuggestionProvider> ctx = parse.getContext().getLastChild();
        List<ParsedCommandNode<ISuggestionProvider>> nodes = ctx.getNodes();
        int lastEnd = offset;
        int argDepth = 0;

        for (int i = 0; i < nodes.size(); i++)
        {
            ParsedCommandNode<ISuggestionProvider> parsedNode = nodes.get(i);
            StringRange range = parsedNode.getRange();
            int start = Math.min(fullText.length(), range.getStart() + offset);
            int end = Math.min(fullText.length(), range.getEnd() + offset);
            if (start >= end)
            {
                continue;
            }
            CompletionSnapshot.SpanKind kind;
            if (i == 0)
            {
                kind = CompletionSnapshot.SpanKind.COMMAND_VALID;
            }
            else if (parsedNode.getNode() instanceof LiteralCommandNode)
            {
                kind = CompletionSnapshot.SpanKind.LITERAL;
            }
            else
            {
                kind = CompletionSnapshot.SpanKind.ARGUMENT;
            }
            spans.add(new CompletionSnapshot.HighlightSpan(start, end, kind, argDepth));
            if (kind == CompletionSnapshot.SpanKind.ARGUMENT)
            {
                argDepth++;
            }
            lastEnd = Math.max(lastEnd, end);
        }

        // Unparsed tail: mark unknown root command or syntax error in red
        if (lastEnd < fullText.length())
        {
            int tailStart = lastEnd;
            while (tailStart < fullText.length() && fullText.charAt(tailStart) == ' ')
            {
                tailStart++;
            }
            if (tailStart < fullText.length())
            {
                if (nodes.isEmpty())
                {
                    int firstSpace = fullText.indexOf(' ', tailStart);
                    int cmdEnd = firstSpace < 0 ? fullText.length() : firstSpace;
                    String cmdName = fullText.substring(tailStart, cmdEnd);
                    boolean known = ClientCommandManager.getInstance().isKnownCommand(cmdName);
                    spans.add(new CompletionSnapshot.HighlightSpan(
                            tailStart,
                            cmdEnd,
                            known ? CompletionSnapshot.SpanKind.COMMAND_VALID : CompletionSnapshot.SpanKind.COMMAND_INVALID,
                            0
                    ));
                    if (cmdEnd < fullText.length())
                    {
                        spans.add(new CompletionSnapshot.HighlightSpan(cmdEnd, fullText.length(), CompletionSnapshot.SpanKind.PLAIN, 0));
                    }
                }
                else if (!parse.getExceptions().isEmpty() || parse.getReader().canRead())
                {
                    spans.add(new CompletionSnapshot.HighlightSpan(tailStart, fullText.length(), CompletionSnapshot.SpanKind.ERROR, argDepth));
                }
            }
        }
        return spans;
    }

    private void extractErrorsAndUsage(
            CommandDispatcher<ISuggestionProvider> dispatcher,
            ParseResults<ISuggestionProvider> parse,
            ISuggestionProvider provider,
            int offset,
            int bodyCursor
    )
    {
        this.errorMessage = null;
        this.errorPosition = -1;
        this.usageHints = Collections.emptyList();

        if (!parse.getExceptions().isEmpty())
        {
            CommandSyntaxException ex = parse.getExceptions().values().iterator().next();
            this.errorMessage = ex.getMessage();
            this.errorPosition = ex.getCursor() >= 0 ? ex.getCursor() + offset : -1;
        }

        CommandContextBuilder<ISuggestionProvider> lastCtx = parse.getContext().getLastChild();
        List<ParsedCommandNode<ISuggestionProvider>> nodes = lastCtx.getNodes();
        if (!nodes.isEmpty())
        {
            CommandNode<ISuggestionProvider> lastNode = nodes.get(nodes.size() - 1).getNode();
            Map<CommandNode<ISuggestionProvider>, String> smartUsage = dispatcher.getSmartUsage(lastNode, provider);
            if (!smartUsage.isEmpty())
            {
                List<String> hints = new ArrayList<>(Math.min(MAX_USAGE_HINTS, smartUsage.size()));
                for (String u : smartUsage.values())
                {
                    hints.add(u);
                    if (hints.size() >= MAX_USAGE_HINTS)
                    {
                        break;
                    }
                }
                this.usageHints = hints;
            }
        }
    }

    private void publishSnapshot()
    {
        this.cachedSnapshot = new CompletionSnapshot(
                this.rawInput,
                this.cursor,
                this.commandBlockMode,
                this.historySearchMode,
                this.historyQuery,
                this.highlightSpans,
                this.errorMessage,
                this.errorPosition,
                this.usageHints,
                this.suggestions,
                this.selectedIndex,
                this.ghostSuffix,
                this.ghostFromHistory
        );
        for (Consumer<CompletionSnapshot> listener : this.listeners)
        {
            listener.accept(this.cachedSnapshot);
        }
    }

    private static String longestCommonPrefix(List<Suggestion> list)
    {
        if (list.isEmpty())
        {
            return "";
        }
        String prefix = list.get(0).getText();
        for (int i = 1; i < list.size() && !prefix.isEmpty(); i++)
        {
            String next = list.get(i).getText();
            int max = Math.min(prefix.length(), next.length());
            int match = 0;
            while (match < max && Character.toLowerCase(prefix.charAt(match)) == Character.toLowerCase(next.charAt(match)))
            {
                match++;
            }
            prefix = prefix.substring(0, match);
        }
        return prefix;
    }

    private static int findTokenStart(String text, int cursor)
    {
        int pos = Math.min(cursor, text.length());
        while (pos > 0 && text.charAt(pos - 1) != ' ')
        {
            pos--;
        }
        return pos;
    }

    private static int findTokenEnd(String text, int cursor)
    {
        int pos = Math.min(cursor, text.length());
        while (pos < text.length() && text.charAt(pos) != ' ')
        {
            pos++;
        }
        return pos;
    }

    public record TextEdit(String newText, int newCursor, boolean closedMenu) {}
}
