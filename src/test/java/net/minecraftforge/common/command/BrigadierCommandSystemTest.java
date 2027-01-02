package net.minecraftforge.common.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.RootCommandNode;
import io.netty.buffer.Unpooled;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec2f;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.client.chat.suggestion.CommandHistory;
import net.minecraftforge.client.chat.suggestion.ManCommand;
import net.minecraftforge.common.ForgeEarlyConfig;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.command.argument.BlockPosArgument;
import net.minecraftforge.common.command.argument.EntityArgument;
import net.minecraftforge.common.command.argument.EnumArgument;
import net.minecraftforge.common.command.argument.NBTCompoundTagArgument;
import net.minecraftforge.common.command.argument.ResourceLocationArgument;
import net.minecraftforge.common.command.argument.StructuredNbtSchemaRegistry;
import net.minecraftforge.common.command.network.CommandTreeCodec;
import net.minecraftforge.common.command.network.PacketSuggestionsResponse;
import net.minecraftforge.event.BrigadierCommandEvent;
import net.minecraftforge.event.RegisterCommandSchemasEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import net.minecraftforge.server.command.CommandTreeBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BrigadierCommandSystemTest
{
    private static final Unsafe UNSAFE = getUnsafe();

    enum TestMode { ALPHA, BETA, GAMMA }

    private static Unsafe getUnsafe()
    {
        try
        {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        }
        catch (ReflectiveOperationException failure)
        {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private static <T> T allocate(Class<T> type)
    {
        try
        {
            return type.cast(UNSAFE.allocateInstance(type));
        }
        catch (InstantiationException failure)
        {
            throw new RuntimeException(failure);
        }
    }

    private static void setField(Class<?> owner, Object target, String name, Object value) throws ReflectiveOperationException
    {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static CommandSource dummySource(int permLevel, List<String> capturedMessages)
    {
        ICommandSender sender = new ICommandSender()
        {
            @Override public String getName() { return "Tester"; }
            @Override public boolean canUseCommand(int perm, String cmd) { return permLevel >= perm; }
            @Override public net.minecraft.world.World getEntityWorld() { return null; }
            @Override public MinecraftServer getServer() { return null; }
            @Override public void sendMessage(ITextComponent component) { capturedMessages.add(component.getUnformattedText()); }
        };
        return new CommandSource(sender, null, null, Vec3d.ZERO, Vec2f.ZERO, null, permLevel, false);
    }

    @Test
    void integratedServerCheatFlagDoesNotGrantOwnerPermissions() throws Exception
    {
        IntegratedServer server = allocate(IntegratedServer.class);
        setField(MinecraftServer.class, server, "serverOwner", "host");
        WorldServer world = allocate(WorldServer.class);
        setField(World.class, world, "worldInfo", new CheatsWorldInfo());
        server.worlds = new WorldServer[] { world };

        ProbePlayerMP player = allocate(ProbePlayerMP.class);
        CommandSource source = CommandSource.fromSender(player, server);
        assertEquals(Commands.LEVEL_ALL, source.getPermissionLevel());
        assertFalse(source.hasPermission(Commands.LEVEL_OWNERS));
        assertFalse(source.canUseCommand(1, "anything"));

        player.allowedLevel = Commands.LEVEL_GAMEMASTERS;
        source = CommandSource.fromSender(player, server);
        assertEquals(Commands.LEVEL_GAMEMASTERS, source.getPermissionLevel());
        assertTrue(source.hasPermission(Commands.LEVEL_GAMEMASTERS));
        assertFalse(source.hasPermission(Commands.LEVEL_ADMINS));
    }

    @Test
    void smartMatchRankingFollowsZshOrder()
    {
        int exactPrefix = ISuggestionProvider.matchScore("mine", "minecraft:diamond_sword");
        int nsPathPrefix = ISuggestionProvider.matchScore("diam", "minecraft:diamond_sword");
        int wordBoundary = ISuggestionProvider.matchScore("sword", "minecraft:diamond_sword");
        int substring = ISuggestionProvider.matchScore("mond", "minecraft:diamond_sword");
        int subsequence = ISuggestionProvider.matchScore("dsw", "minecraft:diamond_sword");
        int noMatch = ISuggestionProvider.matchScore("xyz", "minecraft:diamond_sword");

        assertEquals(0, exactPrefix);
        assertEquals(1, nsPathPrefix);
        assertEquals(2, wordBoundary);
        assertEquals(3, substring);
        assertEquals(4, subsequence);
        assertEquals(-1, noMatch);
    }

    @Test
    void nativeBrigadierCommandExecutesAndValidates()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        AtomicInteger sum = new AtomicInteger();

        manager.getDispatcher().register(
                Commands.literal("add")
                        .then(Commands.argument("a", IntegerArgumentType.integer(0, 100))
                                .then(Commands.argument("b", IntegerArgumentType.integer(0, 100))
                                        .executes(ctx -> {
                                            int val = IntegerArgumentType.getInteger(ctx, "a")
                                                    + IntegerArgumentType.getInteger(ctx, "b");
                                            sum.set(val);
                                            return val;
                                        })))
        );

        List<String> msgs = new ArrayList<>();
        CommandSource src = dummySource(4, msgs);
        int result = manager.executeNative(src.getSender(), null, "/add 12 30");
        assertEquals(42, result);
        assertEquals(42, sum.get());

        // Invalid range triggers friendly failure message
        int bad = manager.executeNative(src.getSender(), null, "/add 999 1");
        assertEquals(0, bad);
        assertFalse(msgs.isEmpty());
    }

    @Test
    void nativeExecutionPreservesGreedyArgumentWhitespace()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        AtomicReference<String> captured = new AtomicReference<>();
        manager.getDispatcher().register(
                Commands.literal("native")
                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    captured.set(StringArgumentType.getString(ctx, "text"));
                                    return 1;
                                })));

        CommandSource source = dummySource(4, new ArrayList<>());
        assertEquals(1, manager.executeNative(source.getSender(), null, "  /native hello  "));
        assertEquals("hello  ", captured.get());
    }

    @Test
    void brigadierCommandEventCanCancelNativeExecution()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        AtomicInteger executions = new AtomicInteger();
        manager.getDispatcher().register(
                Commands.literal("native")
                        .then(Commands.literal("run")
                                .executes(ctx -> {
                                    executions.incrementAndGet();
                                    return 1;
                                })));

        AtomicReference<BrigadierCommandEvent> captured = new AtomicReference<>();
        AtomicBoolean cancel = new AtomicBoolean();
        IEventListener listener = event -> {
            BrigadierCommandEvent commandEvent = (BrigadierCommandEvent) event;
            captured.set(commandEvent);
            if (cancel.get()) commandEvent.setCanceled(true);
        };
        MinecraftForge.EVENT_BUS.addListener(BrigadierCommandEvent.class, EventPriority.NORMAL, listener, null);
        try
        {
            CommandSource source = dummySource(4, new ArrayList<>());
            assertEquals(1, manager.executeNative(source.getSender(), null, "/native run"));
            assertEquals(1, executions.get());
            assertNotNull(captured.get());
            assertEquals("native run", captured.get().getInput());
            assertSame(source.getSender(), captured.get().getSource().getSender());

            cancel.set(true);
            assertEquals(0, manager.executeNative(source.getSender(), null, "/native run"));
            assertEquals(1, executions.get(), "Canceled event must prevent dispatch");
        }
        finally
        {
            MinecraftForge.EVENT_BUS.removeListener(listener);
        }
    }

    @Test
    void legacyCommandsAndAliasesRetainRegisteredCase()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        AtomicInteger completions = new AtomicInteger();
        ICommand command = new CommandBase()
        {
            @Override public String getName() { return "Foo"; }
            @Override public List<String> getAliases() { return List.of("F", "Alias"); }
            @Override public String getUsage(ICommandSender sender) { return "/Foo ..."; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
            @Override
            public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos pos)
            {
                completions.incrementAndGet();
                return List.of("legacy");
            }
        };

        manager.initializeServer(null, Map.of("Foo", command, "F", command, "Alias", command), Commands.EnvironmentType.ALL);
        assertNotNull(manager.getDispatcher().getRoot().getChild("Foo"));
        assertNull(manager.getDispatcher().getRoot().getChild("foo"));
        assertNotNull(manager.getDispatcher().getRoot().getChild("F"));
        assertNotNull(manager.getDispatcher().getRoot().getChild("Alias"));

        Suggestions suggestions = manager.getSuggestions(dummySource(4, new ArrayList<>()), "/F ", 3, null).join();
        assertEquals(List.of("legacy"), suggestions.getList().stream().map(Suggestion::getText).toList());
        assertEquals(1, completions.get());
    }

    @Test
    void schemaBindingAndLegacyFallbackWorkWithoutTakingOverExecution()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();

        ICommand legacyModCmd = new CommandBase()
        {
            @Override public String getName() { return "thaum"; }
            @Override public String getUsage(ICommandSender sender) { return "/thaum ..."; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
            @Override
            public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos pos)
            {
                if (args.length == 2 && "legacy".equals(args[0]))
                {
                    return List.of("aspect_ignis", "aspect_aqua");
                }
                return List.of();
            }
        };

        RegisterCommandSchemasEvent schemaEvent = new RegisterCommandSchemasEvent();
        // Describe an installed command
        schemaEvent.describe("thaum", root -> root
                .then(Commands.literal("research")
                        .then(Commands.argument("mode", EnumArgument.enumArgument(TestMode.class))))
                .fallbackToLegacy());
        // Describe a non-existent soft-dep mod command (must be ignored safely)
        schemaEvent.describe("not_installed_mod", root -> root.then(Commands.literal("ping")));

        // Add a DECORATE completion provider attaching tooltips
        schemaEvent.contribute(new ICommandCompletionProvider()
        {
            @Override public Set<String> targetCommands() { return Set.of("thaum"); }
            @Override public Mode mode() { return Mode.DECORATE; }
            @Override
            public CompletableFuture<Suggestions> suggest(CompletionContext ctx)
            {
                List<Suggestion> decorated = new ArrayList<>();
                for (Suggestion s : ctx.existingSuggestions().getList())
                {
                    decorated.add(new Suggestion(s.getRange(), s.getText(), new LiteralMessage("mod-tip:" + s.getText())));
                }
                return CompletableFuture.completedFuture(new Suggestions(ctx.existingSuggestions().getRange(), decorated));
            }
        });

        manager.applySchemasAndProviders(schemaEvent.getSchemas(), schemaEvent.getProviders());
        manager.initializeServer(null, Map.of("thaum", legacyModCmd), Commands.EnvironmentType.ALL);
        manager.applySchemasAndProviders(schemaEvent.getSchemas(), schemaEvent.getProviders());
        manager.onLegacyCommandRegistered(legacyModCmd, null);

        // Schema-only binding must NOT claim native execution
        assertFalse(manager.isNativeBrigadierCommand("thaum"));
        assertNull(manager.getDispatcher().getRoot().getChild("not_installed_mod"));

        CommandSource src = dummySource(4, new ArrayList<>());
        Suggestions enumSugg = manager.getSuggestions(src, "/thaum research ", "/thaum research ".length(), null).join();
        List<String> texts = enumSugg.getList().stream().map(Suggestion::getText).toList();
        assertTrue(texts.containsAll(List.of("alpha", "beta", "gamma")), "Expected enum suggestions, got: " + texts);
        assertTrue(enumSugg.getList().stream().allMatch(s -> s.getTooltip() != null && s.getTooltip().getString().startsWith("mod-tip:")));

        // Unmodeled branch falls back to legacy getTabCompletions
        Suggestions legacySugg = manager.getSuggestions(src, "/thaum legacy ", "/thaum legacy ".length(), null).join();
        List<String> legacyTexts = legacySugg.getList().stream().map(Suggestion::getText).toList();
        assertTrue(legacyTexts.containsAll(List.of("aspect_ignis", "aspect_aqua")), "Expected legacy fallback, got: " + legacyTexts);
    }

    @Test
    void legacyCompletionFallbackRequiresPermissionAndFailsClosed()
    {
        AtomicBoolean queried = new AtomicBoolean();
        ICommand command = new CommandBase()
        {
            @Override public String getName() { return "locked"; }
            @Override public String getUsage(ICommandSender sender) { return "/locked"; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
            @Override public boolean checkPermission(MinecraftServer server, ICommandSender sender)
            {
                throw new IllegalStateException("permission backend unavailable");
            }
            @Override public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos pos)
            {
                queried.set(true);
                return List.of("secret_value");
            }
        };
        BrigadierCommandManager manager = new BrigadierCommandManager();
        manager.initializeServer(null, Map.of("locked", command), Commands.EnvironmentType.ALL);
        Suggestions result = manager.getSuggestions(dummySource(4, new ArrayList<>()), "/locked ", 8, null).join();
        assertTrue(result.isEmpty());
        assertFalse(queried.get());
    }

    @Test
    void filteredTreeRedirectsOnlyToVisibleCopies()
    {
        CommandSource source = dummySource(4, new ArrayList<>());
        var hiddenTarget = Commands.literal("z")
                .then(Commands.literal("secret").requires(ignored -> false))
                .build();
        RootCommandNode<CommandSource> root = new RootCommandNode<>();
        root.addChild(Commands.literal("a").redirect(hiddenTarget).build());
        root.addChild(hiddenTarget);

        RootCommandNode<CommandSource> filtered = CommandHelper.copyVisibleTree(root, node -> node.canUse(source));
        assertSame(filtered.getChild("z"), filtered.getChild("a").getRedirect());
        assertNotSame(hiddenTarget, filtered.getChild("a").getRedirect());
        assertNull(filtered.getChild("z").getChild("secret"));
    }

    @Test
    void redirectOnlyTargetsRemainFilteredAfterSync()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        var target = Commands.literal("target")
                .then(Commands.literal("public"))
                .then(Commands.literal("secret").requires(ignored -> false)).build();
        var denied = Commands.literal("denied").requires(ignored -> false).build();
        manager.getDispatcher().register(Commands.literal("alias").redirect(target));
        manager.getDispatcher().register(Commands.literal("blocked").redirect(denied));
        CommandSource source = dummySource(4, new ArrayList<>());
        var filtered = manager.getFilteredRoot(source);
        assertNotNull(filtered.getChild("alias"));
        assertNotSame(target, filtered.getChild("alias").getRedirect());
        assertNull(filtered.getChild("blocked"));
        var suggestions = manager.getSuggestions(source, "/alias ", 7, null).join();
        assertEquals(List.of("public"), suggestions.getList().stream().map(s -> s.getText()).toList());

        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        try
        {
            CommandTreeCodec.write(buf, filtered);
            var decoded = CommandTreeCodec.read(buf, Commands.CommandBuildContext.client());
            assertNull(decoded.getChild("target"));
            var redirected = decoded.getChild("alias").getRedirect();
            assertNotNull(redirected.getChild("public"));
            assertNull(redirected.getChild("secret"));
        }
        finally
        {
            buf.release();
        }
    }

    @Test
    void aliasesInheritPrimaryFallbackPolicy()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        AtomicInteger strictCalls = new AtomicInteger();
        AtomicInteger looseCalls = new AtomicInteger();
        ICommand strict = new CommandBase()
        {
            @Override public String getName() { return "strict"; }
            @Override public List<String> getAliases() { return List.of("s"); }
            @Override public String getUsage(ICommandSender sender) { return "/strict ..."; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
            @Override public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos pos)
            {
                strictCalls.incrementAndGet();
                return List.of("strict-legacy");
            }
        };
        ICommand loose = new CommandBase()
        {
            @Override public String getName() { return "loose"; }
            @Override public List<String> getAliases() { return List.of("l"); }
            @Override public String getUsage(ICommandSender sender) { return "/loose ..."; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
            @Override public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos pos)
            {
                looseCalls.incrementAndGet();
                return List.of("loose-legacy");
            }
        };
        RegisterCommandSchemasEvent schemas = new RegisterCommandSchemasEvent();
        schemas.describe("strict", root -> root.then(Commands.literal("known")));
        schemas.describe("loose", root -> root.then(Commands.literal("known")).fallbackToLegacy());

        manager.initializeServer(null, Map.of(), Commands.EnvironmentType.ALL);
        manager.applySchemasAndProviders(schemas.getSchemas(), schemas.getProviders());
        manager.onLegacyCommandRegistered(strict, null);
        manager.onLegacyCommandRegistered(loose, null);

        assertFalse(manager.hasLegacyFallback("s"));
        assertTrue(manager.hasLegacyFallback("l"));
        String strictInput = "/s unknown ";
        assertTrue(manager.getSuggestions(dummySource(4, new ArrayList<>()), strictInput, strictInput.length(), null).join().isEmpty());
        assertEquals(0, strictCalls.get());

        String looseInput = "/l unknown ";
        Suggestions looseSuggestions = manager.getSuggestions(
                dummySource(4, new ArrayList<>()), looseInput, looseInput.length(), null).join();
        assertEquals(List.of("loose-legacy"), looseSuggestions.getList().stream().map(Suggestion::getText).toList());
        assertEquals(1, looseCalls.get());
    }

    @Test
    void nativeCompletionDoesNotExposeDeniedChildOrInvokeProviders()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        manager.getDispatcher().register(Commands.literal("guarded")
                .then(Commands.literal("secret").requires(ignored -> false)
                        .then(Commands.argument("value", StringArgumentType.word())
                                .suggests((context, builder) -> CompletableFuture.completedFuture(
                                        builder.suggest("classified").build())))));
        manager.getDispatcher().register(Commands.literal("privatearg")
                .then(Commands.argument("value", StringArgumentType.word()).requires(ignored -> false)
                        .suggests((context, builder) -> builder.suggest("classified").buildFuture())));
        manager.getDispatcher().register(Commands.literal("mixed")
                .then(Commands.literal("secret").requires(ignored -> false))
                .then(Commands.argument("fallback", StringArgumentType.word())));
        AtomicBoolean providerCalled = new AtomicBoolean();
        manager.applySchemasAndProviders(Map.of(), List.of(new ICommandCompletionProvider()
        {
            @Override
            public CompletableFuture<Suggestions> suggest(CompletionContext context)
            {
                providerCalled.set(true);
                return CompletableFuture.completedFuture(context.builder().suggest("provider-secret").build());
            }
        }));

        Suggestions result = manager.getSuggestions(dummySource(4, new ArrayList<>()),
                "/guarded secret ", "/guarded secret ".length(), null).join();
        assertTrue(result.isEmpty());
        assertFalse(providerCalled.get());

        Suggestions partial = manager.getSuggestions(dummySource(4, new ArrayList<>()), "/guarded sec", 12, null).join();
        assertTrue(partial.isEmpty());
        for (String input : List.of("/guarded ", "/mixed ", "/privatearg ", "/mixed secret "))
        {
            assertTrue(manager.getSuggestions(dummySource(4, new ArrayList<>()), input, input.length(), null).join().isEmpty());
        }
        assertFalse(providerCalled.get());
    }

    @Test
    void throwingNativeRequirementIsExcludedFromFilteredTree()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        manager.getDispatcher().register(Commands.literal("unstable")
                .requires(ignored -> { throw new IllegalStateException("permission failure"); }));
        CommandSource source = dummySource(4, new ArrayList<>());
        assertNull(manager.getFilteredRoot(source).getChild("unstable"));
        assertTrue(manager.getSuggestions(source, "/unstable ", 10, null).join().isEmpty());
    }

    @Test
    void sharedPrefixKeepsPublicCompletionsThroughAlias()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        var target = manager.getDispatcher().register(Commands.literal("target")
                .then(Commands.literal("secret").requires(ignored -> false))
                .then(Commands.literal("section")));
        manager.getDispatcher().register(Commands.literal("alias").redirect(target));
        String input = "/alias sec";
        var results = manager.getSuggestions(dummySource(4, new ArrayList<>()), input, input.length(), null).join();
        assertEquals(List.of("section"), results.getList().stream().map(s -> s.getText()).toList());
    }

    @Test
    void commandTreeBaseAutoExpandsSubcommands()
    {
        BrigadierCommandManager manager = new BrigadierCommandManager();
        CommandTreeBase tree = new CommandTreeBase()
        {
            @Override public String getName() { return "mytool"; }
            @Override public String getUsage(ICommandSender sender) { return "/mytool"; }
        };
        tree.addSubcommand(new CommandBase()
        {
            @Override public String getName() { return "tps"; }
            @Override public String getUsage(ICommandSender sender) { return "/mytool tps"; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
        });
        tree.addSubcommand(new CommandBase()
        {
            @Override public String getName() { return "entities"; }
            @Override public String getUsage(ICommandSender sender) { return "/mytool entities"; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
        });

        manager.initializeServer(null, Map.of("mytool", tree), Commands.EnvironmentType.ALL);
        CommandSource src = dummySource(4, new ArrayList<>());
        Suggestions sugg = manager.getSuggestions(src, "/mytool ", "/mytool ".length(), null).join();
        List<String> texts = sugg.getList().stream().map(Suggestion::getText).toList();
        assertTrue(texts.containsAll(List.of("tps", "entities")), "Expected auto-expanded subcommands, got: " + texts);
    }

    @Test
    void commandTreeCodecRoundTripPreservesNodesArgumentsAndRedirects()
    {
        CommandDispatcher<CommandSource> serverDispatcher = new CommandDispatcher<>();
        var primary = serverDispatcher.register(
                Commands.literal("spawn")
                        .then(Commands.argument("target", EntityArgument.players())
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 64))
                                                .then(Commands.argument("mode", EnumArgument.enumArgument(TestMode.class))
                                                        .executes(ctx -> 1)))))
        );
        serverDispatcher.register(Commands.literal("sp").redirect(primary, ctx -> ctx.getSource()));
        serverDispatcher.register(Commands.literal("spawnfork").fork(primary, ctx -> List.of(ctx.getSource())));

        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        try
        {
            CommandTreeCodec.write(buf, serverDispatcher.getRoot());
            RootCommandNode<ISuggestionProvider> decoded = CommandTreeCodec.read(buf, Commands.CommandBuildContext.client());

            assertNotNull(decoded.getChild("spawn"));
            assertNotNull(decoded.getChild("sp"));
            assertNotNull(decoded.getChild("spawnfork"));
            assertSame(decoded.getChild("spawn"), decoded.getChild("sp").getRedirect());
            assertNotNull(decoded.getChild("sp").getRedirectModifier());
            assertFalse(decoded.getChild("sp").isFork());
            assertSame(decoded.getChild("spawn"), decoded.getChild("spawnfork").getRedirect());
            assertNotNull(decoded.getChild("spawnfork").getRedirectModifier());
            assertTrue(decoded.getChild("spawnfork").isFork());

            CommandDispatcher<ISuggestionProvider> clientDispatcher = new CommandDispatcher<>(decoded);
            ISuggestionProvider clientProvider = dummySource(4, new ArrayList<>());
            Suggestions enumSuggestions = clientDispatcher
                    .getCompletionSuggestions(clientDispatcher.parse("sp @p ~ ~ ~ 10 ", clientProvider))
                    .join();
            List<String> modes = enumSuggestions.getList().stream().map(Suggestion::getText).toList();
            assertTrue(modes.containsAll(List.of("alpha", "beta", "gamma")), "Decoded redirect+enum suggestions: " + modes);
        }
        finally
        {
            buf.release();
        }
    }

    @Test
    void askServerSuggestionUsesCursorInsideArgument()
    {
        AtomicInteger capturedCursor = new AtomicInteger(-1);
        ICommandSender sender = new ICommandSender()
        {
            @Override public String getName() { return "Tester"; }
            @Override public boolean canUseCommand(int perm, String command) { return true; }
            @Override public net.minecraft.world.World getEntityWorld() { return null; }
            @Override public MinecraftServer getServer() { return null; }
            @Override public void sendMessage(ITextComponent component) {}
        };
        CommandSource source = new CommandSource(sender, null, null, Vec3d.ZERO, Vec2f.ZERO, null, 4, false)
        {
            @Override
            public CompletableFuture<Suggestions> customSuggestion(com.mojang.brigadier.context.CommandContext<?> context, int cursor)
            {
                capturedCursor.set(cursor);
                return CompletableFuture.completedFuture(Suggestions.empty().join());
            }
        };
        @SuppressWarnings("unchecked")
        com.mojang.brigadier.suggestion.SuggestionProvider<CommandSource> askServer =
                (com.mojang.brigadier.suggestion.SuggestionProvider<CommandSource>)
                        (com.mojang.brigadier.suggestion.SuggestionProvider<?>) SuggestionProviders.ASK_SERVER;
        CommandDispatcher<CommandSource> commandDispatcher = new CommandDispatcher<>();
        commandDispatcher.register(Commands.literal("give")
                .then(Commands.argument("player", StringArgumentType.word())
                        .then(Commands.argument("item", StringArgumentType.word())
                                .suggests(askServer))));
        String input = "give Steve minecraft:diamond_sword";
        int cursor = input.indexOf("diamond") + 3;
        commandDispatcher.getCompletionSuggestions(commandDispatcher.parse(input, source), cursor).join();
        assertEquals(cursor, capturedCursor.get());
    }

    @Test
    void commandTreeCodecRejectsOversizedAndCyclicInput()
    {
        PacketBuffer oversized = new PacketBuffer(Unpooled.buffer());
        try
        {
            oversized.writeVarInt(1);
            oversized.writeByte(0);
            oversized.writeVarInt(Integer.MAX_VALUE);
            assertThrows(IllegalArgumentException.class,
                    () -> CommandTreeCodec.read(oversized, Commands.CommandBuildContext.client()));
        }
        finally
        {
            oversized.release();
        }

        PacketBuffer cyclic = new PacketBuffer(Unpooled.buffer());
        try
        {
            cyclic.writeVarInt(2);
            cyclic.writeByte(0);
            cyclic.writeVarInt(1);
            cyclic.writeVarInt(1);
            cyclic.writeByte(1);
            cyclic.writeVarInt(1);
            cyclic.writeVarInt(0);
            cyclic.writeString("loop");
            cyclic.writeVarInt(0);
            assertThrows(IllegalArgumentException.class,
                    () -> CommandTreeCodec.read(cyclic, Commands.CommandBuildContext.client()));
        }
        finally
        {
            cyclic.release();
        }
    }

    @Test
    void suggestionResponseRejectsMalformedRangesAndCounts()
    {
        assertMalformedSuggestionResponse(-1, 0, 0);
        assertMalformedSuggestionResponse(0, -1, 0);
        assertMalformedSuggestionResponse(Integer.MAX_VALUE, 1, 0);
        assertMalformedSuggestionResponse(0, 0, -1);
        assertMalformedSuggestionResponse(0, 0, 1);

        PacketBuffer trailing = new PacketBuffer(Unpooled.buffer());
        try
        {
            trailing.writeVarInt(1);
            trailing.writeVarInt(0);
            trailing.writeVarInt(0);
            trailing.writeVarInt(0);
            trailing.writeByte(0);
            assertThrows(IllegalArgumentException.class,
                    () -> new PacketSuggestionsResponse().fromBytes(trailing));
        }
        finally
        {
            trailing.release();
        }
    }

    private static void assertMalformedSuggestionResponse(int start, int length, int count)
    {
        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        try
        {
            buf.writeVarInt(1);
            buf.writeVarInt(start);
            buf.writeVarInt(length);
            buf.writeVarInt(count);
            assertThrows(IllegalArgumentException.class,
                    () -> new PacketSuggestionsResponse().fromBytes(buf));
        }
        finally
        {
            buf.release();
        }
    }

    @Test
    void suggestionResponseRoundTripPreservesRangeTextAndTooltip()
    {
        StringRange range = StringRange.between(0, 3);
        Suggestions expected = new Suggestions(range,
                List.of(new Suggestion(range, "day", new LiteralMessage("Daytime"))));
        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        try
        {
            new PacketSuggestionsResponse(42, expected).toBytes(buf);
            PacketSuggestionsResponse decoded = new PacketSuggestionsResponse();
            decoded.fromBytes(buf);
            assertEquals(42, decoded.getTransactionId());
            assertEquals(range, decoded.getSuggestions().getRange());
            assertEquals(1, decoded.getSuggestions().getList().size());
            Suggestion suggestion = decoded.getSuggestions().getList().getFirst();
            assertEquals("day", suggestion.getText());
            assertEquals("Daytime", suggestion.getTooltip().getString());
        }
        finally
        {
            buf.release();
        }
    }

    @Test
    void unknownArgumentPayloadIsSkippedWithoutLosingFollowingFields()
    {
        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        try
        {
            buf.writeResourceLocation(new net.minecraft.util.ResourceLocation("othermod", "unknown"));
            buf.writeVarInt(3);
            buf.writeBytes(new byte[] {1, 2, 3});
            buf.writeInt(0x12345678);
            assertNotNull(net.minecraftforge.common.command.argument.ArgumentTypeInfos.deserializeArgument(
                    buf, Commands.CommandBuildContext.client()));
            assertEquals(0x12345678, buf.readInt());
        }
        finally
        {
            buf.release();
        }
    }

    @Test
    void commandHistoryProvidesZshAutosuggestionsAndReverseSearch()
    {
        CommandHistory history = CommandHistory.getInstance();
        history.clear();
        history.record("/gamemode creative");
        history.record("/give @p minecraft:diamond_sword 1");
        history.record("/give @p minecraft:apple 16");
        history.record("/give @p minecraft:diamond_sword 1");

        // Most recent matching prefix wins for autosuggestion
        assertEquals("e @p minecraft:diamond_sword 1", history.findAutosuggestionSuffix("/giv", false));

        // Reverse fuzzy search finds diamond_sword via abbreviation
        List<CommandHistory.HistoryEntry> found = history.search("dsw", 5);
        assertFalse(found.isEmpty());
        assertEquals("/give @p minecraft:diamond_sword 1", found.get(0).command());
        assertEquals(2, found.get(0).useCount());

        // Frecency boost reflects repeated usage
        assertTrue(history.frecencyBoost("minecraft:diamond_sword") > history.frecencyBoost("minecraft:apple"));
        history.clearAllScopes();
    }

    @Test
    void historyPrivacyFilterBlocksSensitiveCommandsAndIsolatesScopes()
    {
        CommandHistory history = CommandHistory.getInstance();
        history.clearAllScopes();
        String[] prevIgnored = ForgeEarlyConfig.commandHistoryIgnoredCommands;
        try
        {
            ForgeEarlyConfig.commandHistoryIgnoredCommands = ForgeEarlyConfig.DEFAULT_COMMAND_HISTORY_IGNORED_COMMANDS.clone();

            history.setActiveScope("server:survival.example.com");
            history.record("/login superSecret123");
            history.record("/register pass pass");
            history.record("/msg Alice secret note");
            history.record("/minecraft:tell Bob hello");
            history.record("/tp @s 0 64 0");

            // Only non-sensitive command should be recorded
            assertEquals(1, history.getEntries().size());
            assertEquals("/tp @s 0 64 0", history.getEntries().get(0).command());
            assertNull(history.findAutosuggestionSuffix("/log", false));

            // Customizing the ignored list allows archiving /msg while blocking custom /pin
            ForgeEarlyConfig.commandHistoryIgnoredCommands = new String[] {"login", "pin"};
            history.record("/pin 9876");
            history.record("/msg Alice keep this");
            assertEquals(2, history.getEntries().size());
            assertEquals("/msg Alice keep this", history.getEntries().get(0).command());

            // Switching to another world/server isolates history
            history.setActiveScope("singleplayer:TestWorld");
            assertTrue(history.getEntries().isEmpty());
            history.record("/gamemode creative");
            assertEquals(1, history.getEntries().size());

            // Switching back restores server scope
            history.setActiveScope("server:survival.example.com");
            assertEquals(2, history.getEntries().size());
            assertEquals("/msg Alice keep this", history.getEntries().get(0).command());
        }
        finally
        {
            ForgeEarlyConfig.commandHistoryIgnoredCommands = prevIgnored;
            history.clearAllScopes();
        }
    }

    @Test
    void emptyHistorySearchAlwaysAppliesPrivacyFilter()
    {
        CommandHistory history = CommandHistory.getInstance();
        try
        {
            history.clearAllScopes();
            history.record("/login secret-value");
            history.record("/time set day");
            assertEquals(List.of("/time set day"), history.search("", 10).stream()
                    .map(CommandHistory.HistoryEntry::command)
                    .toList());
        }
        finally
        {
            history.clearAllScopes();
        }
    }

    @Test
    void addingSensitiveCommandRemovesItFromAllHistoryReadPaths()
    {
        CommandHistory history = CommandHistory.getInstance();
        try
        {
            history.clearAllScopes();
            history.setActiveScope("server:privacy-test");
            history.record("/customsecret token-value");
            CommandHistory.addSensitiveCommand("customsecret");
            assertTrue(history.getEntries().isEmpty());
            assertTrue(history.search("", 10).isEmpty());
            assertNull(history.findPrefixMatch("/customsecret", 0, false));
            assertNull(history.findAutosuggestionSuffix("/customsecret", false));
        }
        finally
        {
            CommandHistory.removeSensitiveCommand("customsecret");
            history.clearAllScopes();
        }
    }

    @Test
    void fuzzyMatchingToggleRespectsStrictPrefixMode()
    {
        boolean prev = ForgeEarlyConfig.commandSmartMatching;
        try
        {
            ForgeEarlyConfig.commandSmartMatching = false;
            assertEquals(0, ISuggestionProvider.matchScore("mine", "minecraft:diamond_sword"));
            assertEquals(1, ISuggestionProvider.matchScore("diam", "minecraft:diamond_sword"));
            assertEquals(-1, ISuggestionProvider.matchScore("sword", "minecraft:diamond_sword"));
            assertEquals(-1, ISuggestionProvider.matchScore("dsw", "minecraft:diamond_sword"));
        }
        finally
        {
            ForgeEarlyConfig.commandSmartMatching = prev;
        }
    }

    @Test
    void blockPosArgumentSuggestsTargetedBlockCoordinates()
    {
        CommandDispatcher<ISuggestionProvider> dispatcher = new CommandDispatcher<>();
        dispatcher.register(
                com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("setblock")
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<ISuggestionProvider, BlockPosArgument.Coordinates>argument("pos", BlockPosArgument.blockPos()))
        );
        ISuggestionProvider provider = new CommandSource(
                dummySource(4, new ArrayList<>()).getSender(),
                null, null, Vec3d.ZERO, Vec2f.ZERO, null, 4, false
        )
        {
            @Override
            public BlockPos getTargetedBlockPos()
            {
                return new BlockPos(10, 64, -5);
            }
        };

        Suggestions sugg = dispatcher.getCompletionSuggestions(dispatcher.parse("setblock ", provider)).join();
        List<String> texts = sugg.getList().stream().map(Suggestion::getText).toList();
        assertTrue(texts.contains("10 64 -5"), "Expected targeted block coordinates, got: " + texts);
        assertTrue(texts.contains("~ ~ ~"), "Expected relative coordinates, got: " + texts);
    }

    @Test
    void manCommandFormatsUsageTreeAliasesAndSuggestsSubcommands()
    {
        CommandDispatcher<ISuggestionProvider> dispatcher = new CommandDispatcher<>();
        var timeNode = dispatcher.register(
                com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("time")
                        .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("set")
                                .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("day"))
                                .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<ISuggestionProvider, Integer>argument("value", IntegerArgumentType.integer(0))))
                        .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("query")
                                .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("daytime")))
        );
        dispatcher.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("t").redirect(timeNode));

        ISuggestionProvider provider = dummySource(4, new ArrayList<>());

        // Overview lists commands
        List<String> overview = ManCommand.formatOverview(dispatcher);
        assertTrue(overview.stream().anyMatch(l -> l.contains("/time")));

        // Full command manual shows branches
        List<String> timeMan = ManCommand.formatManual(dispatcher, provider, "time");
        assertTrue(timeMan.stream().anyMatch(l -> l.contains("MAN: /time")));
        assertTrue(timeMan.stream().anyMatch(l -> l.contains("set") && l.contains("day")));
        assertTrue(timeMan.stream().anyMatch(l -> l.contains("query") && l.contains("daytime")));

        // Alias resolves redirect and displays alias header
        List<String> aliasMan = ManCommand.formatManual(dispatcher, provider, "t");
        assertTrue(aliasMan.stream().anyMatch(l -> l.contains("Alias of: /time")));

        // Subcommand drill-down
        List<String> subMan = ManCommand.formatManual(dispatcher, provider, "time set");
        assertTrue(subMan.stream().anyMatch(l -> l.contains("MAN: /time set")));
        assertTrue(subMan.stream().anyMatch(l -> l.contains("<value>")));

        // Tab completion for /man path
        Suggestions rootSugg = ManCommand.suggestPathInDispatcher(
                dispatcher,
                new com.mojang.brigadier.suggestion.SuggestionsBuilder("man ", 4)
        ).join();
        assertTrue(rootSugg.getList().stream().map(Suggestion::getText).toList().containsAll(List.of("time", "t")));

        Suggestions subSugg = ManCommand.suggestPathInDispatcher(
                dispatcher,
                new com.mojang.brigadier.suggestion.SuggestionsBuilder("man time ", 4)
        ).join();
        assertTrue(subSugg.getList().stream().map(Suggestion::getText).toList().containsAll(List.of("set", "query")));
    }

    @Test
    void entitySelectorSuggestsInnerAttributesAndDeduplicatesUsedKeys()
    {
        CommandDispatcher<ISuggestionProvider> dispatcher = new CommandDispatcher<>();
        dispatcher.register(
                com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("kill")
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<ISuggestionProvider, EntityArgument.SelectorInput>argument("target", EntityArgument.entities()))
        );
        ISuggestionProvider provider = dummySource(4, new ArrayList<>());

        // After '@e[', suggests attribute keys including type=, r=, m=, tag=
        Suggestions keys = dispatcher.getCompletionSuggestions(dispatcher.parse("kill @e[", provider)).join();
        List<String> keyTexts = keys.getList().stream().map(Suggestion::getText).toList();
        assertTrue(keyTexts.containsAll(List.of("type=", "r=", "m=", "tag=")), "Got: " + keyTexts);

        // After 'type=zombie,tag=boss,', 'type=' is deduplicated out while repeatable 'tag=' remains
        Suggestions nextKeys = dispatcher.getCompletionSuggestions(dispatcher.parse("kill @e[type=zombie,tag=boss,", provider)).join();
        List<String> nextKeyTexts = nextKeys.getList().stream().map(Suggestion::getText).toList();
        assertFalse(nextKeyTexts.contains("type="), "Already-used key 'type=' should be omitted");
        assertTrue(nextKeyTexts.contains("tag="), "Repeatable key 'tag=' should remain available");
        assertTrue(nextKeyTexts.contains("r="), "Unused key 'r=' should be suggested");

        // After 'm=', suggests game modes
        Suggestions modes = dispatcher.getCompletionSuggestions(dispatcher.parse("kill @e[m=", provider)).join();
        List<String> modeTexts = modes.getList().stream().map(Suggestion::getText).toList();
        assertTrue(modeTexts.containsAll(List.of("survival", "creative", "adventure", "spectator")), "Got: " + modeTexts);
    }

    @Test
    void resourceSuggestionFoldsHierarchicalPathsSegmentBySegment()
    {
        boolean prev = ForgeEarlyConfig.commandSmartMatching;
        try
        {
            ForgeEarlyConfig.commandSmartMatching = true;
            List<net.minecraft.util.ResourceLocation> resources = new ArrayList<>();
            for (int i = 1; i <= 8; i++)
            {
                resources.add(new net.minecraft.util.ResourceLocation("mypack", "skills/combat/move_" + i));
                resources.add(new net.minecraft.util.ResourceLocation("mypack", "skills/magic/spell_" + i));
            }
            resources.add(new net.minecraft.util.ResourceLocation("minecraft", "block.stone.break"));
            resources.add(new net.minecraft.util.ResourceLocation("minecraft", "block.stone.place"));

            // Top-level folds into path segments instead of dumping all 18 full IDs
            Suggestions folded = ISuggestionProvider.suggestResource(
                    resources,
                    new com.mojang.brigadier.suggestion.SuggestionsBuilder("playsound ", 10)
            ).join();
            List<String> foldedTexts = folded.getList().stream().map(Suggestion::getText).toList();
            assertTrue(foldedTexts.contains("mypack:skills/"), "Expected folded segment 'mypack:skills/', got: " + foldedTexts);
            assertTrue(foldedTexts.contains("minecraft:block."), "Expected folded segment 'minecraft:block.', got: " + foldedTexts);
            assertTrue(foldedTexts.size() < resources.size());

            // Expanding 'mypack:skills/' reveals the next segment level
            Suggestions nextLevel = ISuggestionProvider.suggestResource(
                    resources,
                    new com.mojang.brigadier.suggestion.SuggestionsBuilder("playsound mypack:skills/", 10)
            ).join();
            List<String> nextTexts = nextLevel.getList().stream().map(Suggestion::getText).toList();
            assertTrue(nextTexts.containsAll(List.of("mypack:skills/combat/", "mypack:skills/magic/")), "Got: " + nextTexts);
        }
        finally
        {
            ForgeEarlyConfig.commandSmartMatching = prev;
        }
    }

    @Test
    void structuredNbtArgumentSuggestsNestedKeysValuesAndModSchemas()
    {
        net.minecraft.util.ResourceLocation customSword = new net.minecraft.util.ResourceLocation("mymod", "mana_blade");
        StructuredNbtSchemaRegistry.registerScopedField(
                customSword,
                StructuredNbtSchemaRegistry.NbtFieldSpec.of("ManaCharge", StructuredNbtSchemaRegistry.FieldType.INTEGER, "Stored mana", List.of("100", "500"))
        );

        CommandDispatcher<ISuggestionProvider> dispatcher = new CommandDispatcher<>();
        dispatcher.register(
                com.mojang.brigadier.builder.LiteralArgumentBuilder.<ISuggestionProvider>literal("give")
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<ISuggestionProvider, net.minecraft.util.ResourceLocation>argument("item", ResourceLocationArgument.id())
                                .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<ISuggestionProvider, net.minecraft.nbt.NBTTagCompound>argument("nbt", NBTCompoundTagArgument.compoundTag())))
        );
        ISuggestionProvider provider = dummySource(4, new ArrayList<>());

        // Root compound suggests vanilla + scoped mod fields
        Suggestions rootSugg = dispatcher.getCompletionSuggestions(dispatcher.parse("give mymod:mana_blade {", provider)).join();
        List<String> rootTexts = rootSugg.getList().stream().map(Suggestion::getText).toList();
        assertTrue(rootTexts.contains("display:{}"), "Got: " + rootTexts);
        assertTrue(rootTexts.contains("Unbreakable:"), "Got: " + rootTexts);
        assertTrue(rootTexts.contains("ManaCharge:"), "Scoped mod NBT field should be suggested, got: " + rootTexts);

        // Boolean value completion after ':'
        Suggestions boolVals = dispatcher.getCompletionSuggestions(dispatcher.parse("give mymod:mana_blade {Unbreakable:", provider)).join();
        assertTrue(boolVals.getList().stream().map(Suggestion::getText).toList().containsAll(List.of("1b", "0b")));

        // Nested display compound keys
        Suggestions nested = dispatcher.getCompletionSuggestions(dispatcher.parse("give mymod:mana_blade {display:{", provider)).join();
        List<String> nestedTexts = nested.getList().stream().map(Suggestion::getText).toList();
        assertTrue(nestedTexts.containsAll(List.of("Name:", "Lore:[]", "color:")), "Got: " + nestedTexts);
    }

    @Test
    void commandHistoryPersistsAcrossRestartsExcludingSensitiveCommands(@TempDir Path tempDir)
    {
        CommandHistory history = CommandHistory.getInstance();
        Path file = tempDir.resolve("history.json");
        try
        {
            history.clearAllScopes();
            history.setStoragePath(file);
            history.setActiveScope("singleplayer:Alpha");
            history.record("/login secret");
            history.record("/gamemode creative");
            history.record("/gamemode creative");

            // Simulate restart: wipe memory and reload from disk
            history.setStoragePath(null);
            history.clearAllScopes();
            history.setStoragePath(file);
            history.setActiveScope("singleplayer:Alpha");

            assertEquals(1, history.getEntries().size());
            assertEquals("/gamemode creative", history.getEntries().get(0).command());
            assertEquals(2, history.getEntries().get(0).useCount());
        }
        finally
        {
            history.setStoragePath(null);
            history.clearAllScopes();
        }
    }

    @Test
    void clearingHistoryIsPersisted(@TempDir Path tempDir) throws Exception
    {
        CommandHistory history = CommandHistory.getInstance();
        Path file = tempDir.resolve("history-clear.json");
        try
        {
            history.setStoragePath(null);
            history.clearAllScopes();
            history.setStoragePath(file);
            history.setActiveScope("singleplayer:ClearTest");
            history.record("/gamemode creative");
            assertTrue(Files.readString(file).contains("gamemode creative"));

            history.clear();
            assertFalse(Files.readString(file).contains("gamemode creative"));
            history.record("/time set day");
            history.clearAllScopes();
            assertFalse(Files.readString(file).contains("time set day"));

            history.setStoragePath(null);
            history.setStoragePath(file);
            history.setActiveScope("singleplayer:ClearTest");
            assertTrue(history.getEntries().isEmpty());
        }
        finally
        {
            history.setStoragePath(null);
            history.clearAllScopes();
        }
    }

    @Test
    void loadingSensitiveHistoryAlsoRemovesItFromDisk(@TempDir Path tempDir) throws Exception
    {
        CommandHistory history = CommandHistory.getInstance();
        Path file = tempDir.resolve("history-privacy.json");
        try
        {
            history.setStoragePath(null);
            history.clearAllScopes();
            Files.writeString(file, "{\"singleplayer:PrivacyTest\":["
                    + "{\"command\":\"/login secret\",\"useCount\":1,\"lastUsedSeq\":1},"
                    + "{\"command\":\"/gamemode creative\",\"useCount\":1,\"lastUsedSeq\":2}]}");
            history.setStoragePath(file);
            String persisted = Files.readString(file);
            assertFalse(persisted.contains("secret"));
            assertTrue(persisted.contains("gamemode creative"));
            history.setActiveScope("singleplayer:PrivacyTest");
            assertEquals(List.of("/gamemode creative"),
                    history.getEntries().stream().map(CommandHistory.HistoryEntry::command).toList());
        }
        finally
        {
            history.setStoragePath(null);
            history.clearAllScopes();
        }
    }

    @Test
    void jsonCommandSchemaLoaderParsesDirectoryAndProvidesCompletions(@TempDir Path tempDir) throws Exception
    {
        String json = """
                {
                  "command": "custommod",
                  "fallbackToLegacy": true,
                  "children": [
                    {
                      "type": "literal",
                      "name": "aspect",
                      "children": [
                        {
                          "type": "argument",
                          "name": "name",
                          "argumentType": "word",
                          "suggestions": [
                            { "text": "aer", "tooltip": "Air aspect" },
                            { "text": "ignis", "tooltip": "Fire aspect" }
                          ]
                        }
                      ]
                    },
                    {
                      "type": "literal",
                      "name": "level",
                      "children": [
                        {
                          "type": "argument",
                          "name": "value",
                          "argumentType": "integer",
                          "min": 1,
                          "max": 10
                        }
                      ]
                    }
                  ]
                }
                """;
        java.nio.file.Files.writeString(tempDir.resolve("custommod.json"), json, java.nio.charset.StandardCharsets.UTF_8);

        RegisterCommandSchemasEvent event = new RegisterCommandSchemasEvent();
        int loaded = JsonCommandSchemaLoader.loadFromDirectory(tempDir, event);
        assertEquals(1, loaded);

        BrigadierCommandManager manager = new BrigadierCommandManager();
        ICommand legacy = new CommandBase()
        {
            @Override public String getName() { return "custommod"; }
            @Override public String getUsage(ICommandSender sender) { return "/custommod"; }
            @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) {}
        };
        manager.initializeServer(null, Map.of("custommod", legacy), Commands.EnvironmentType.ALL);
        manager.applySchemasAndProviders(event.getSchemas(), event.getProviders());
        manager.onLegacyCommandRegistered(legacy, null);

        CommandSource src = dummySource(4, new ArrayList<>());
        Suggestions sub = manager.getSuggestions(src, "/custommod ", "/custommod ".length(), null).join();
        assertTrue(sub.getList().stream().map(Suggestion::getText).toList().containsAll(List.of("aspect", "level")));

        Suggestions aspects = manager.getSuggestions(src, "/custommod aspect ", "/custommod aspect ".length(), null).join();
        assertEquals(2, aspects.getList().size());
        assertTrue(aspects.getList().stream().anyMatch(s -> "ignis".equals(s.getText())
                && s.getTooltip() != null && "Fire aspect".equals(s.getTooltip().getString())));
    }

    @Test
    void remoteSuggestionDebouncerCoalescesRapidBurst() throws Exception
    {
        net.minecraftforge.client.chat.suggestion.ClientCommandManager.Debouncer debouncer =
                new net.minecraftforge.client.chat.suggestion.ClientCommandManager.Debouncer(40L);
        AtomicInteger executions = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> lastValue = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);

        for (int i = 1; i <= 5; i++)
        {
            final String val = "req-" + i;
            debouncer.submit(() -> {
                executions.incrementAndGet();
                lastValue.set(val);
                latch.countDown();
            });
            Thread.sleep(5);
        }

        assertTrue(latch.await(2, java.util.concurrent.TimeUnit.SECONDS));
        Thread.sleep(60);
        assertEquals(1, executions.get(), "Rapid burst should coalesce into a single debounced dispatch");
        assertEquals("req-5", lastValue.get());
    }

    private static final class CheatsWorldInfo extends WorldInfo
    {
        CheatsWorldInfo()
        {
            super();
            setAllowCommands(true);
        }
    }

    private static final class ProbePlayerMP extends EntityPlayerMP
    {
        private int allowedLevel;

        ProbePlayerMP()
        {
            super(null, null, null, null);
        }

        @Override
        public boolean canUseCommand(int permLevel, String commandName)
        {
            return this.allowedLevel >= permLevel;
        }

        @Override
        public World getEntityWorld()
        {
            return null;
        }
    }
}
