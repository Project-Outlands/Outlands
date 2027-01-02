package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.network.play.client.CPacketTabComplete;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec2f;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.RegisterClientCommandSchemasEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.command.BrigadierCommandManager;
import net.minecraftforge.common.command.CommandHelper;
import net.minecraftforge.common.command.CommandSchemaBuilder;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.common.command.ICommandCompletionProvider;
import net.minecraftforge.common.command.ISuggestionProvider;
import net.minecraftforge.common.command.JsonCommandSchemaLoader;
import net.minecraftforge.common.command.VanillaCommandSchemas;
import net.minecraftforge.common.command.network.CommandNetworkHandler;
import net.minecraftforge.common.command.network.PacketSyncCommandTree;
import net.minecraftforge.event.BrigadierCommandEvent;
import net.minecraftforge.event.RegisterCommandSchemasEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Client-side command manager mirroring NeoForge's {@code ClientCommandHandler} tree merging:
 * <ul>
 *   <li>Hosts client-only Brigadier commands registered via {@link RegisterClientCommandsEvent}</li>
 *   <li>Receives server Brigadier command trees via {@link PacketSyncCommandTree} and merges them</li>
 *   <li>Supports client-side schema overlays ({@link RegisterClientCommandSchemasEvent}) for non-Outlands servers</li>
 *   <li>Tracks transaction-ID-correlated remote suggestion requests with automatic legacy fallback</li>
 * </ul>
 */
@SideOnly(Side.CLIENT)
public final class ClientCommandManager
{
    private static final long REMOTE_DEBOUNCE_MS = 60L;
    private static final ClientCommandManager INSTANCE = new ClientCommandManager();
    private static final ScheduledExecutorService DEBOUNCE_EXECUTOR = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Outlands-CmdDebounce");
        t.setDaemon(true);
        return t;
    });

    private final CommandDispatcher<CommandSource> clientExecutionDispatcher = new CommandDispatcher<>();
    private final Set<String> nativeClientCommands = new HashSet<>();
    private final Map<String, List<CommandSchemaBuilder>> clientSchemaOverlays = new HashMap<>();
    private final List<ICommandCompletionProvider> clientProviders = new ArrayList<>();

    private final AtomicInteger transactionCounter = new AtomicInteger(1);
    private final Map<Integer, CompletableFuture<Suggestions>> pendingRemoteRequests = new ConcurrentHashMap<>();
    private final Object debounceLock = new Object();
    @Nullable
    private ScheduledFuture<?> pendingRemoteDebounce;
    @Nullable
    private CompletableFuture<Suggestions> pendingDebouncedFuture;
    @Nullable
    private ScheduledFuture<?> pendingLegacyDebounce;

    private CommandDispatcher<ISuggestionProvider> mergedDispatcher = new CommandDispatcher<>();
    @Nullable
    private RootCommandNode<ISuggestionProvider> serverSyncedRoot;
    private boolean serverSupportsProtocol = false;
    private final Set<String> knownLegacyServerCommands = new HashSet<>();
    private WeakReference<NetHandlerPlayClient> lastConnection = new WeakReference<>(null);
    private boolean initialized = false;

    private ClientCommandManager() {}

    public static ClientCommandManager getInstance()
    {
        return INSTANCE;
    }

    public void initListeners()
    {
        CommandNetworkHandler.setClientListeners(
                this::onServerTreePacket,
                this::onServerSuggestionsResponse
        );
    }

    /**
     * Ensures client command dispatchers and schemas are initialized for the current connection.
     */
    public void ensureConnectionSynced()
    {
        Minecraft mc = Minecraft.getMinecraft();
        NetHandlerPlayClient connection = mc.player != null ? mc.player.connection : null;
        if (connection != this.lastConnection.get() || !this.initialized)
        {
            this.lastConnection = new WeakReference<>(connection);
            this.serverSyncedRoot = null;
            this.serverSupportsProtocol = false;
            this.knownLegacyServerCommands.clear();
            this.pendingRemoteRequests.clear();
            if (!this.initialized && mc.gameDir != null)
            {
                CommandHistory.getInstance().setStoragePath(mc.gameDir.toPath().resolve("outlands_command_history.json"));
            }
            CommandHistory.getInstance().setActiveScope(resolveHistoryScope(mc));
            rebuildClientCommands();
            rebuildMergedDispatcher();
            this.initialized = true;
        }
    }

    private static String resolveHistoryScope(Minecraft mc)
    {
        if (mc.isSingleplayer() && mc.getIntegratedServer() != null)
        {
            return "singleplayer:" + mc.getIntegratedServer().getFolderName();
        }
        if (mc.getCurrentServerData() != null && mc.getCurrentServerData().serverIP != null)
        {
            return "server:" + mc.getCurrentServerData().serverIP.toLowerCase(Locale.ROOT);
        }
        return "global";
    }

    public boolean isServerProtocolActive()
    {
        return this.serverSupportsProtocol;
    }

    public CommandDispatcher<ISuggestionProvider> getMergedDispatcher()
    {
        ensureConnectionSynced();
        return this.mergedDispatcher;
    }

    public List<ICommandCompletionProvider> getClientProviders()
    {
        return Collections.unmodifiableList(this.clientProviders);
    }

    public void recordKnownLegacyCommand(String name)
    {
        if (name == null || name.isEmpty())
        {
            return;
        }
        String normalized = name.startsWith("/") ? name.substring(1) : name;
        if (!normalized.isEmpty() && !normalized.contains(" "))
        {
            this.knownLegacyServerCommands.add(normalized.toLowerCase(Locale.ROOT));
        }
    }

    public boolean isKnownCommand(String name)
    {
        if (name == null || name.isEmpty())
        {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return this.mergedDispatcher.getRoot().getChild(lower) != null
                || this.knownLegacyServerCommands.contains(lower)
                || ClientCommandHandler.instance.getCommands().containsKey(name)
                || ClientCommandHandler.instance.getCommands().containsKey(lower);
    }

    /**
     * Executes a native client-only Brigadier command if registered.
     * Returns {@code true} if handled on the client (should not be sent to the server).
     */
    public boolean tryExecuteClientCommand(String rawInput)
    {
        String normalized = normalizeClientCommandInput(rawInput);
        if (normalized == null)
        {
            return false;
        }
        ensureConnectionSynced();
        String cmdName = BrigadierCommandManager.extractCommandName(normalized);
        if (cmdName.isEmpty() || !this.nativeClientCommands.contains(cmdName))
        {
            return false;
        }
        if (shouldYieldBuiltInManToServer(cmdName, this.serverSyncedRoot))
        {
            return false;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null)
        {
            return false;
        }
        CommandSource source = CommandSource.fromSender(mc.player, mc.getIntegratedServer());
        try
        {
            if (MinecraftForge.EVENT_BUS.post(new BrigadierCommandEvent(this.clientExecutionDispatcher, source, normalized)))
            {
                return false;
            }
            this.clientExecutionDispatcher.execute(normalized, source);
        }
        catch (Exception e)
        {
            source.sendFailure(e.getMessage() != null ? e.getMessage() : "Client command failed");
        }
        return true;
    }

    @Nullable
    static String normalizeClientCommandInput(@Nullable String rawInput)
    {
        if (rawInput == null)
        {
            return null;
        }
        String stripped = rawInput.stripLeading();
        if (!stripped.startsWith("/"))
        {
            return null;
        }
        return BrigadierCommandManager.stripLeadingSlash(stripped);
    }

    static boolean shouldYieldBuiltInManToServer(String commandName, @Nullable RootCommandNode<ISuggestionProvider> serverRoot)
    {
        return "man".equals(commandName) && serverRoot != null && serverRoot.getChild("man") != null;
    }

    /**
     * Requests dynamic suggestions from the server via {@code OUTLANDS_CMD} protocol with a 60ms
     * debounce window so rapid typing coalesces into a single network packet.
     */
    public CompletableFuture<Suggestions> requestRemoteSuggestions(
            String normalizedInput,
            int cursor,
            @Nullable BlockPos targetPos
    )
    {
        if (!this.serverSupportsProtocol)
        {
            return Suggestions.empty();
        }
        CompletableFuture<Suggestions> future = new CompletableFuture<>();
        synchronized (this.debounceLock)
        {
            if (this.pendingRemoteDebounce != null)
            {
                this.pendingRemoteDebounce.cancel(false);
            }
            if (this.pendingDebouncedFuture != null && !this.pendingDebouncedFuture.isDone())
            {
                this.pendingDebouncedFuture.complete(Suggestions.empty().join());
            }
            this.pendingDebouncedFuture = future;
            this.pendingRemoteDebounce = DEBOUNCE_EXECUTOR.schedule(() -> {
                Minecraft.getMinecraft().addScheduledTask(() -> {
                    if (future.isDone() || !this.serverSupportsProtocol)
                    {
                        return;
                    }
                    int txId = this.transactionCounter.incrementAndGet();
                    this.pendingRemoteRequests.put(txId, future);
                    if (this.pendingRemoteRequests.size() > 32)
                    {
                        this.pendingRemoteRequests.entrySet().removeIf(e -> e.getKey() < txId - 16);
                    }
                    CommandNetworkHandler.sendSuggestionRequest(txId, normalizedInput, cursor, targetPos);
                });
            }, REMOTE_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }
        return future;
    }

    /**
     * Debounces legacy 1.12.2 {@code CPacketTabComplete} packets when connected to non-Outlands servers.
     */
    public void scheduleLegacyTabComplete(String prefix, @Nullable BlockPos targetPos, boolean commandBlockMode)
    {
        synchronized (this.debounceLock)
        {
            if (this.pendingLegacyDebounce != null)
            {
                this.pendingLegacyDebounce.cancel(false);
            }
            this.pendingLegacyDebounce = DEBOUNCE_EXECUTOR.schedule(() -> {
                Minecraft.getMinecraft().addScheduledTask(() -> {
                    Minecraft mc = Minecraft.getMinecraft();
                    if (!this.serverSupportsProtocol && mc.player != null && mc.player.connection != null && !prefix.isEmpty())
                    {
                        mc.player.connection.sendPacket(new CPacketTabComplete(prefix, targetPos, commandBlockMode));
                    }
                });
            }, REMOTE_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Generic debounced dispatcher utility (package/public for unit testing and custom UI extensions).
     */
    public static final class Debouncer
    {
        private final long delayMs;
        private final Object lock = new Object();
        @Nullable
        private ScheduledFuture<?> scheduled;

        public Debouncer(long delayMs)
        {
            this.delayMs = Math.max(0L, delayMs);
        }

        public void submit(Runnable task)
        {
            synchronized (this.lock)
            {
                if (this.scheduled != null)
                {
                    this.scheduled.cancel(false);
                }
                this.scheduled = DEBOUNCE_EXECUTOR.schedule(task, this.delayMs, TimeUnit.MILLISECONDS);
            }
        }

        public void cancel()
        {
            synchronized (this.lock)
            {
                if (this.scheduled != null)
                {
                    this.scheduled.cancel(false);
                    this.scheduled = null;
                }
            }
        }
    }

    public ClientSuggestionProvider createSuggestionProvider(@Nullable BlockPos targetPos)
    {
        return new ClientSuggestionProvider(this, targetPos);
    }

    private void onServerTreePacket(PacketSyncCommandTree packet)
    {
        Minecraft.getMinecraft().addScheduledTask(() -> {
            try
            {
                ensureConnectionSynced();
                RootCommandNode<ISuggestionProvider> decoded = packet.decodeRoot();
                this.serverSyncedRoot = decoded;
                this.serverSupportsProtocol = true;
                rebuildClientCommands();
                rebuildMergedDispatcher();
            }
            catch (RuntimeException | LinkageError failure)
            {
                this.serverSyncedRoot = null;
                this.serverSupportsProtocol = false;
                rebuildMergedDispatcher();
                org.apache.logging.log4j.LogManager.getLogger("Outlands Commands")
                        .warn("Rejected invalid server command tree, using vanilla completion", failure);
            }
        });
    }

    private void onServerSuggestionsResponse(int transactionId, Suggestions suggestions)
    {
        Minecraft.getMinecraft().addScheduledTask(() -> {
            CompletableFuture<Suggestions> future = this.pendingRemoteRequests.remove(transactionId);
            if (future != null)
            {
                future.complete(suggestions);
            }
        });
    }

    private void rebuildClientCommands()
    {
        this.clientExecutionDispatcher.getRoot().getChildren().clear();
        this.nativeClientCommands.clear();
        this.clientSchemaOverlays.clear();
        this.clientProviders.clear();

        // 1. Built-in client Brigadier commands (/man) + NeoForge-compatible RegisterClientCommandsEvent
        ManCommand.register(this.clientExecutionDispatcher);
        RegisterClientCommandsEvent clientEvent = new RegisterClientCommandsEvent(
                this.clientExecutionDispatcher,
                Commands.CommandBuildContext.client()
        );
        MinecraftForge.EVENT_BUS.post(clientEvent);
        for (CommandNode<CommandSource> child : this.clientExecutionDispatcher.getRoot().getChildren())
        {
            this.nativeClientCommands.add(child.getName().toLowerCase(Locale.ROOT));
        }

        // 2. Client schema overlays (vanilla schemas + config/command_schemas/*.json + third-party client-only compat mods)
        RegisterCommandSchemasEvent vanillaHolder = new RegisterCommandSchemasEvent();
        VanillaCommandSchemas.registerAll(vanillaHolder);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.gameDir != null)
        {
            JsonCommandSchemaLoader.loadFromDirectory(
                    mc.gameDir.toPath().resolve("config").resolve("command_schemas"),
                    vanillaHolder
            );
        }
        vanillaHolder.getSchemas().forEach((k, v) ->
                this.clientSchemaOverlays.computeIfAbsent(k, unused -> new ArrayList<>()).addAll(v));

        RegisterClientCommandSchemasEvent overlayEvent = new RegisterClientCommandSchemasEvent();
        MinecraftForge.EVENT_BUS.post(overlayEvent);
        overlayEvent.getSchemas().forEach((k, v) ->
                this.clientSchemaOverlays.computeIfAbsent(k, unused -> new ArrayList<>()).addAll(v));
        this.clientProviders.addAll(overlayEvent.getProviders());
        this.clientProviders.sort(Comparator.comparingInt(ICommandCompletionProvider::priority).reversed());
    }

    /**
     * Merges client commands, server synced tree, and client-side schema overlays into a single
     * {@link CommandDispatcher} for local parsing, syntax highlighting, and completion.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void rebuildMergedDispatcher()
    {
        RootCommandNode<ISuggestionProvider> mergedRoot = new RootCommandNode<>();

        // 1. Client-side Brigadier commands take highest precedence
        Map<CommandNode<CommandSource>, CommandNode<ISuggestionProvider>> clientMap = new HashMap<>();
        clientMap.put(this.clientExecutionDispatcher.getRoot(), mergedRoot);
        CommandHelper.mergeCommandNode(
                this.clientExecutionDispatcher.getRoot(),
                mergedRoot,
                clientMap,
                node -> true,
                node -> (com.mojang.brigadier.builder.ArgumentBuilder) node.createBuilder()
        );

        // 2. Server-synced authoritative tree (if connected to an Outlands server)
        if (this.serverSyncedRoot != null)
        {
            CommandHelper.mergeTrees(mergedRoot, this.serverSyncedRoot);
        }
        else
        {
            // 3. Fallback for vanilla / non-Outlands 1.12.2 servers: attach client schema overlays
            for (List<CommandSchemaBuilder> builders : this.clientSchemaOverlays.values())
            {
                for (CommandSchemaBuilder builder : builders)
                {
                    LiteralCommandNode<CommandSource> schemaNode = builder.build();
                    Map<CommandNode<CommandSource>, CommandNode<ISuggestionProvider>> map = new HashMap<>();
                    RootCommandNode<CommandSource> tempRoot = new RootCommandNode<>();
                    tempRoot.addChild(schemaNode);
                    map.put(tempRoot, mergedRoot);
                    CommandHelper.mergeCommandNode(
                            tempRoot,
                            mergedRoot,
                            map,
                            n -> true,
                            n -> (com.mojang.brigadier.builder.ArgumentBuilder) n.createBuilder()
                    );
                }
            }
        }

        // 4. Legacy ClientCommandHandler ICommands (if not already present)
        for (String legacyClientCmd : ClientCommandHandler.instance.getCommands().keySet())
        {
            String lower = legacyClientCmd.toLowerCase(Locale.ROOT);
            if (mergedRoot.getChild(lower) == null)
            {
                mergedRoot.addChild(com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal(lower).build());
            }
        }

        this.mergedDispatcher = new CommandDispatcher<>(mergedRoot);
    }

    /**
     * Client-side {@link CommandSource} backed by live {@link Minecraft} state.
     */
    public static final class ClientSuggestionProvider extends CommandSource
    {
        private final ClientCommandManager manager;
        @Nullable
        private final BlockPos targetPos;

        ClientSuggestionProvider(ClientCommandManager manager, @Nullable BlockPos targetPos)
        {
            this(manager, targetPos, Minecraft.getMinecraft());
        }

        private ClientSuggestionProvider(ClientCommandManager manager, @Nullable BlockPos targetPos, Minecraft mc)
        {
            super(mc.player, mc.getIntegratedServer(), mc.world, position(mc), rotation(mc), mc.player,
                    Commands.LEVEL_OWNERS, false);
            this.manager = manager;
            this.targetPos = targetPos;
        }

        private static Vec3d position(Minecraft mc)
        {
            return mc.player != null ? mc.player.getPositionVector() : Vec3d.ZERO;
        }

        private static Vec2f rotation(Minecraft mc)
        {
            return mc.player != null ? new Vec2f(mc.player.rotationPitch, mc.player.rotationYaw) : Vec2f.ZERO;
        }

        @Override
        public Collection<String> getOnlinePlayerNames()
        {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.player == null || mc.player.connection == null)
            {
                return Collections.emptyList();
            }
            List<String> names = new ArrayList<>();
            for (NetworkPlayerInfo info : mc.player.connection.getPlayerInfoMap())
            {
                if (info.getGameProfile() != null && info.getGameProfile().getName() != null)
                {
                    names.add(info.getGameProfile().getName());
                }
            }
            return names;
        }

        @Override
        public Collection<String> getSelectedEntities()
        {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.objectMouseOver != null
                    && mc.objectMouseOver.typeOfHit == RayTraceResult.Type.ENTITY
                    && mc.objectMouseOver.entityHit != null)
            {
                return Collections.singletonList(mc.objectMouseOver.entityHit.getUniqueID().toString());
            }
            return Collections.emptyList();
        }

        @Override
        @Nullable
        public BlockPos getTargetedBlockPos()
        {
            if (this.targetPos != null)
            {
                return this.targetPos;
            }
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.objectMouseOver != null
                    && mc.objectMouseOver.typeOfHit == RayTraceResult.Type.BLOCK)
            {
                return mc.objectMouseOver.getBlockPos();
            }
            return null;
        }

        @Override
        public Collection<String> getAllTeams()
        {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.world != null)
            {
                return mc.world.getScoreboard().getTeamNames();
            }
            return Collections.emptyList();
        }

        @Override
        public Collection<ResourceLocation> getSoundResourceLocations()
        {
            return SoundEvent.REGISTRY.getKeys();
        }

        @Override
        public Collection<ResourceLocation> getRecipeNames()
        {
            return CraftingManager.REGISTRY.getKeys();
        }

        @Override
        public Collection<Integer> getDimensionIds()
        {
            return Arrays.asList(DimensionManager.getIDs());
        }

        @Override
        public boolean hasPermission(int level)
        {
            return true;
        }

        @Override
        public CompletableFuture<Suggestions> customSuggestion(CommandContext<?> context)
        {
            return customSuggestion(context, context.getRange().getEnd());
        }

        @Override
        public CompletableFuture<Suggestions> customSuggestion(CommandContext<?> context, int cursor)
        {
            return this.manager.requestRemoteSuggestions(context.getInput(), cursor, this.targetPos);
        }
    }
}
