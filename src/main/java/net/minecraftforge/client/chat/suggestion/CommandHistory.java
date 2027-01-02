package net.minecraftforge.client.chat.suggestion;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraftforge.common.ForgeEarlyConfig;
import net.minecraftforge.common.command.ISuggestionProvider;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zsh-inspired command history service supporting:
 * <ul>
 *   <li>Inline prefix autosuggestions ({@code zsh-autosuggestions} style)</li>
 *   <li>Reverse incremental fuzzy search ({@code Ctrl+R} style)</li>
 *   <li>Frecency (frequency + recency) weighting for completion candidates</li>
 *   <li>Privacy filtering for sensitive commands ({@code /login}, {@code /register}, {@code /msg}, etc.)</li>
 *   <li>Per-world / per-server scope isolation (configurable via {@link ForgeEarlyConfig#commandHistoryShared})</li>
 * </ul>
 * Exposed as a public API so custom completion UI mods can reuse or extend it.
 */
@SideOnly(Side.CLIENT)
public final class CommandHistory
{
    private static final Logger LOGGER = LogManager.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type DISK_TYPE = new TypeToken<Map<String, List<PersistedEntry>>>() {}.getType();
    private static final int MAX_ENTRIES = 256;
    private static final String GLOBAL_SCOPE = "global";
    private static final CommandHistory INSTANCE = new CommandHistory();

    private static final Set<String> EXTRA_SENSITIVE_COMMANDS = ConcurrentHashMap.newKeySet();

    private final Map<String, HistoryBucket> scopes = new HashMap<>();
    private final LinkedHashMap<String, Long> chatMessages = new LinkedHashMap<>(64, 0.75F, true);
    private String activeScope = GLOBAL_SCOPE;
    @Nullable
    private Path storagePath;
    private boolean loadedFromDisk = false;

    public static CommandHistory getInstance()
    {
        return INSTANCE;
    }

    /**
     * Registers an additional sensitive command name (without leading '/') to exclude from history
     * when {@link ForgeEarlyConfig#commandHistoryPrivacyFilter} is enabled.
     */
    public static void addSensitiveCommand(String commandName)
    {
        String normalized = normalizeCommandName(commandName);
        if (!normalized.isEmpty())
        {
            EXTRA_SENSITIVE_COMMANDS.add(normalized);
            INSTANCE.removeSensitiveEntries();
        }
    }

    /**
     * Removes a programmatically added sensitive command name.
     */
    public static void removeSensitiveCommand(String commandName)
    {
        String normalized = normalizeCommandName(commandName);
        if (!normalized.isEmpty())
        {
            EXTRA_SENSITIVE_COMMANDS.remove(normalized);
        }
    }

    /**
     * Checks whether {@code rawCommand} matches any entry in
     * {@link ForgeEarlyConfig#commandHistoryIgnoredCommands} or {@link #EXTRA_SENSITIVE_COMMANDS}.
     */
    public static boolean isSensitiveCommand(String rawCommand)
    {
        if (rawCommand == null)
        {
            return false;
        }
        String trimmed = rawCommand.trim();
        if (trimmed.startsWith("/"))
        {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isEmpty())
        {
            return false;
        }
        int space = trimmed.indexOf(' ');
        String root = (space < 0 ? trimmed : trimmed.substring(0, space)).toLowerCase(Locale.ROOT);
        int colon = root.indexOf(':');
        String path = colon >= 0 ? root.substring(colon + 1) : null;

        if (EXTRA_SENSITIVE_COMMANDS.contains(root) || (path != null && EXTRA_SENSITIVE_COMMANDS.contains(path)))
        {
            return true;
        }
        String[] configured = ForgeEarlyConfig.commandHistoryIgnoredCommands;
        if (configured != null)
        {
            for (String entry : configured)
            {
                String normalized = normalizeCommandName(entry);
                if (!normalized.isEmpty() && (normalized.equals(root) || normalized.equals(path)))
                {
                    return true;
                }
            }
        }
        return false;
    }

    private static String normalizeCommandName(@Nullable String name)
    {
        if (name == null)
        {
            return "";
        }
        String trimmed = name.trim().toLowerCase(Locale.ROOT);
        return trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
    }

    /**
     * Switches the active history isolation scope (e.g. {@code "singleplayer:MyWorld"} or {@code "server:play.example.com"}).
     */
    public synchronized void setActiveScope(@Nullable String scopeKey)
    {
        this.activeScope = (scopeKey == null || scopeKey.isBlank()) ? GLOBAL_SCOPE : scopeKey;
    }

    public synchronized String getActiveScope()
    {
        return ForgeEarlyConfig.commandHistoryShared ? GLOBAL_SCOPE : this.activeScope;
    }

    private HistoryBucket currentBucket()
    {
        String key = ForgeEarlyConfig.commandHistoryShared ? GLOBAL_SCOPE : this.activeScope;
        return this.scopes.computeIfAbsent(key, k -> new HistoryBucket());
    }

    private static boolean isVisible(HistoryEntry entry)
    {
        return !ForgeEarlyConfig.commandHistoryPrivacyFilter || !isSensitiveCommand(entry.command());
    }

    private synchronized void removeSensitiveEntries()
    {
        if (!ForgeEarlyConfig.commandHistoryPrivacyFilter) return;
        for (HistoryBucket bucket : this.scopes.values()) bucket.removeSensitive();
        saveToDisk();
    }

    /**
     * Configures the local file path used to persist non-sensitive command history across restarts
     * and loads existing entries if {@link ForgeEarlyConfig#commandHistoryPersist} is enabled.
     */
    public synchronized void setStoragePath(@Nullable Path path)
    {
        this.storagePath = path;
        this.loadedFromDisk = false;
        if (path != null && ForgeEarlyConfig.commandHistoryPersist)
        {
            loadFromDisk();
        }
    }

    public synchronized void loadFromDisk()
    {
        if (this.storagePath == null || !Files.isRegularFile(this.storagePath))
        {
            this.loadedFromDisk = true;
            return;
        }
        boolean removedSensitiveEntries = false;
        try (Reader reader = Files.newBufferedReader(this.storagePath, StandardCharsets.UTF_8))
        {
            Map<String, List<PersistedEntry>> raw = GSON.fromJson(reader, DISK_TYPE);
            if (raw != null)
            {
                for (Map.Entry<String, List<PersistedEntry>> e : raw.entrySet())
                {
                    if (e.getKey() == null || e.getValue() == null)
                    {
                        continue;
                    }
                    HistoryBucket bucket = this.scopes.computeIfAbsent(e.getKey(), k -> new HistoryBucket());
                    for (PersistedEntry pe : e.getValue())
                    {
                        if (pe != null && pe.command != null && !pe.command.isBlank())
                        {
                            if (ForgeEarlyConfig.commandHistoryPrivacyFilter && isSensitiveCommand(pe.command))
                            {
                                removedSensitiveEntries = true;
                                continue;
                            }
                            bucket.restore(pe.command, Math.max(1, pe.useCount), pe.lastUsedSeq);
                        }
                    }
                }
            }
        }
        catch (Exception e)
        {
            LOGGER.warn("Failed to load command history from {}", this.storagePath, e);
        }
        this.loadedFromDisk = true;
        // Remove filtered entries from the persisted file as well as memory.
        if (removedSensitiveEntries)
        {
            saveToDisk();
        }
    }

    public synchronized void saveToDisk()
    {
        if (!ForgeEarlyConfig.commandHistoryPersist || this.storagePath == null)
        {
            return;
        }
        try
        {
            Path parent = this.storagePath.getParent();
            if (parent != null)
            {
                Files.createDirectories(parent);
            }
            Map<String, List<PersistedEntry>> dump = new LinkedHashMap<>();
            for (Map.Entry<String, HistoryBucket> e : this.scopes.entrySet())
            {
                List<PersistedEntry> list = new ArrayList<>();
                for (HistoryEntry he : e.getValue().entries.values())
                {
                    if (ForgeEarlyConfig.commandHistoryPrivacyFilter && isSensitiveCommand(he.command))
                    {
                        continue;
                    }
                    list.add(new PersistedEntry(he.command, he.useCount, he.lastUsedSeq));
                }
                if (!list.isEmpty())
                {
                    dump.put(e.getKey(), list);
                }
            }
            try (Writer writer = Files.newBufferedWriter(this.storagePath, StandardCharsets.UTF_8))
            {
                GSON.toJson(dump, DISK_TYPE, writer);
            }
        }
        catch (Exception e)
        {
            LOGGER.warn("Failed to save command history to {}", this.storagePath, e);
        }
    }

    /**
     * Records a non-command chat message for {@link ForgeEarlyConfig.GhostTextMode#ALWAYS} ghost predictions.
     */
    public synchronized void recordChatMessage(String rawMessage)
    {
        if (rawMessage == null)
        {
            return;
        }
        String trimmed = rawMessage.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("/"))
        {
            return;
        }
        this.chatMessages.put(trimmed, System.currentTimeMillis());
        while (this.chatMessages.size() > MAX_ENTRIES)
        {
            var it = this.chatMessages.entrySet().iterator();
            if (it.hasNext())
            {
                it.next();
                it.remove();
            }
        }
    }

    /**
     * Finds a chat message ghost suffix when {@link ForgeEarlyConfig.GhostTextMode#ALWAYS} is enabled.
     */
    @Nullable
    public synchronized String findChatAutosuggestionSuffix(String prefix)
    {
        if (prefix == null || prefix.length() < 2 || prefix.startsWith("/"))
        {
            return null;
        }
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> list = new ArrayList<>(this.chatMessages.keySet());
        for (int i = list.size() - 1; i >= 0; i--)
        {
            String msg = list.get(i);
            if (msg.length() > prefix.length() && msg.toLowerCase(Locale.ROOT).startsWith(lower))
            {
                return msg.substring(prefix.length());
            }
        }
        return null;
    }

    /**
     * Records a submitted command (with or without leading '/') into the active history scope.
     * Sensitive commands are skipped when {@link ForgeEarlyConfig#commandHistoryPrivacyFilter} is enabled.
     */
    public synchronized void record(String rawCommand)
    {
        if (rawCommand == null)
        {
            return;
        }
        String trimmed = rawCommand.trim();
        if (trimmed.isEmpty())
        {
            return;
        }
        if (ForgeEarlyConfig.commandHistoryPrivacyFilter && isSensitiveCommand(trimmed))
        {
            return;
        }
        String normalized = trimmed.startsWith("/") ? trimmed : "/" + trimmed;
        currentBucket().record(normalized);
        saveToDisk();
    }

    /**
     * Finds the most recent history entry starting with {@code prefix} (case-insensitive)
     * and returns the remaining suffix to render as inline ghost text.
     */
    @Nullable
    public synchronized String findAutosuggestionSuffix(String prefix, boolean commandBlockMode)
    {
        if (prefix == null || prefix.isEmpty())
        {
            return null;
        }
        if (ForgeEarlyConfig.commandHistoryPrivacyFilter && isSensitiveCommand(prefix))
        {
            return null;
        }
        String normalizedPrefix = (!commandBlockMode || prefix.startsWith("/")) ? prefix : "/" + prefix;
        String lowerPrefix = normalizedPrefix.toLowerCase(Locale.ROOT);

        List<HistoryEntry> list = new ArrayList<>(currentBucket().entries.values());
        for (int i = list.size() - 1; i >= 0; i--)
        {
            String cmd = list.get(i).command;
            if (ForgeEarlyConfig.commandHistoryPrivacyFilter && isSensitiveCommand(cmd)) continue;
            if (cmd.length() > normalizedPrefix.length()
                    && cmd.toLowerCase(Locale.ROOT).startsWith(lowerPrefix))
            {
                return cmd.substring(normalizedPrefix.length());
            }
        }
        return null;
    }

    /**
     * Performs a zsh {@code Ctrl+R} style reverse fuzzy search over recorded commands in the active scope.
     */
    public synchronized List<HistoryEntry> search(String query, int maxResults)
    {
        List<HistoryEntry> all = new ArrayList<>(currentBucket().entries.values());
        all.removeIf(entry -> !isVisible(entry));
        Collections.reverse(all);

        if (query == null || query.isEmpty())
        {
            int limit = Math.max(0, maxResults);
            return all.size() <= limit ? all : all.subList(0, limit);
        }

        List<ScoredHistory> scored = new ArrayList<>();
        for (HistoryEntry entry : all)
        {
            int score = ISuggestionProvider.matchScore(query, entry.command);
            if (score >= 0)
            {
                scored.add(new ScoredHistory(entry, score));
            }
        }
        scored.sort(Comparator.comparingInt((ScoredHistory s) -> s.score)
                .thenComparing(Comparator.comparingLong((ScoredHistory s) -> s.entry.lastUsedSeq).reversed()));

        List<HistoryEntry> out = new ArrayList<>(Math.min(maxResults, scored.size()));
        for (int i = 0; i < scored.size() && i < maxResults; i++)
        {
            out.add(scored.get(i).entry);
        }
        return out;
    }

    /**
     * Finds the previous/next history entry matching a typed prefix (zsh {@code history-search-backward}).
     */
    @Nullable
    public synchronized String findPrefixMatch(String prefix, int skipCount, boolean commandBlockMode)
    {
        String normalizedPrefix = (!commandBlockMode || prefix.startsWith("/")) ? prefix : "/" + prefix;
        String lower = normalizedPrefix.toLowerCase(Locale.ROOT);
        List<HistoryEntry> list = new ArrayList<>(currentBucket().entries.values());
        int matched = 0;
        for (int i = list.size() - 1; i >= 0; i--)
        {
            String cmd = list.get(i).command;
            if (ForgeEarlyConfig.commandHistoryPrivacyFilter && isSensitiveCommand(cmd)) continue;
            if (cmd.toLowerCase(Locale.ROOT).startsWith(lower))
            {
                if (matched == skipCount)
                {
                    return (commandBlockMode && !prefix.startsWith("/") && cmd.startsWith("/"))
                            ? cmd.substring(1)
                            : cmd;
                }
                matched++;
            }
        }
        return null;
    }

    /**
     * Returns a lightweight frecency boost score for ranking completion suggestions.
     */
    public synchronized int frecencyBoost(String candidate)
    {
        if (candidate == null || candidate.isEmpty())
        {
            return 0;
        }
        String key = candidate.startsWith("/") ? candidate.substring(1) : candidate;
        return currentBucket().tokenFrequency.getOrDefault(key.toLowerCase(Locale.ROOT), 0);
    }

    public synchronized List<HistoryEntry> getEntries()
    {
        List<HistoryEntry> list = new ArrayList<>(currentBucket().entries.values().stream().filter(CommandHistory::isVisible).toList());
        Collections.reverse(list);
        return Collections.unmodifiableList(list);
    }

    /**
     * Clears the active history scope.
     */
    public synchronized void clear()
    {
        currentBucket().clear();
        saveToDisk();
    }

    /**
     * Clears all history scopes.
     */
    public synchronized void clearAllScopes()
    {
        this.scopes.clear();
        this.chatMessages.clear();
        this.activeScope = GLOBAL_SCOPE;
        saveToDisk();
    }

    private static final class HistoryBucket
    {
        final LinkedHashMap<String, HistoryEntry> entries = new LinkedHashMap<>(64, 0.75F, true);
        final Map<String, Integer> tokenFrequency = new LinkedHashMap<>();
        long sequence = 0L;

        void restore(String normalized, int useCount, long seq)
        {
            this.sequence = Math.max(this.sequence, seq);
            this.entries.put(normalized, new HistoryEntry(normalized, useCount, seq));
            String body = normalized.startsWith("/") ? normalized.substring(1) : normalized;
            for (String token : body.split("\\s+"))
            {
                if (!token.isEmpty())
                {
                    this.tokenFrequency.merge(token.toLowerCase(Locale.ROOT), useCount, Integer::sum);
                }
            }
        }

        void record(String normalized)
        {
            long seq = ++this.sequence;
            HistoryEntry existing = this.entries.get(normalized);
            int count = existing != null ? existing.useCount + 1 : 1;
            this.entries.put(normalized, new HistoryEntry(normalized, count, seq));

            while (this.entries.size() > MAX_ENTRIES)
            {
                var oldest = this.entries.entrySet().iterator();
                if (oldest.hasNext())
                {
                    oldest.next();
                    oldest.remove();
                }
            }

            String body = normalized.substring(1);
            for (String token : body.split("\\s+"))
            {
                if (!token.isEmpty())
                {
                    this.tokenFrequency.merge(token.toLowerCase(Locale.ROOT), 1, Integer::sum);
                }
            }
        }

        void clear()
        {
            this.entries.clear();
            this.tokenFrequency.clear();
            this.sequence = 0L;
        }

        void removeSensitive()
        {
            entries.entrySet().removeIf(entry -> isSensitiveCommand(entry.getKey()));
            tokenFrequency.clear();
            for (HistoryEntry entry : entries.values())
            {
                String body = entry.command().substring(1);
                for (String token : body.split("\\s+"))
                {
                    if (!token.isEmpty()) tokenFrequency.merge(token.toLowerCase(Locale.ROOT), entry.useCount(), Integer::sum);
                }
            }
        }
    }

    public record HistoryEntry(String command, int useCount, long lastUsedSeq) {}

    private static final class PersistedEntry
    {
        String command;
        int useCount;
        long lastUsedSeq;

        PersistedEntry() {}

        PersistedEntry(String command, int useCount, long lastUsedSeq)
        {
            this.command = command;
            this.useCount = useCount;
            this.lastUsedSeq = lastUsedSeq;
        }
    }

    private record ScoredHistory(HistoryEntry entry, int score) {}
}
