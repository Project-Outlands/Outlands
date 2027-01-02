package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.command.CommandHelper;
import net.minecraftforge.common.command.CommandSource;
import net.minecraftforge.common.command.Commands;
import net.minecraftforge.common.command.ISuggestionProvider;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientCommandManagerTest
{
    @Test
    void mergedClientCommandSuggestionsReceiveCommandSource() throws Exception
    {
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe unsafe = (Unsafe) unsafeField.get(null);
        Minecraft mc = (Minecraft) unsafe.allocateInstance(Minecraft.class);
        Field instanceField = Minecraft.class.getDeclaredField("instance");
        instanceField.setAccessible(true);
        Object previous = instanceField.get(null);
        instanceField.set(null, mc);
        try
        {
            ClientCommandManager.ClientSuggestionProvider provider = ClientCommandManager.getInstance().createSuggestionProvider(null);
            assertTrue(provider instanceof CommandSource);
            assertEquals(Commands.LEVEL_OWNERS, provider.getPermissionLevel());

            CommandDispatcher<CommandSource> clientDispatcher = new CommandDispatcher<>();
            clientDispatcher.register(
                    LiteralArgumentBuilder.<CommandSource>literal("foo")
                            .then(RequiredArgumentBuilder.<CommandSource, String>argument("value", StringArgumentType.word())
                                    .suggests((context, builder) -> {
                                        builder.suggest("level" + context.getSource().getPermissionLevel());
                                        return builder.buildFuture();
                                    })));

            RootCommandNode<ISuggestionProvider> mergedRoot = new RootCommandNode<>();
            Map<CommandNode<CommandSource>, CommandNode<ISuggestionProvider>> mapping = new HashMap<>();
            mapping.put(clientDispatcher.getRoot(), mergedRoot);
            CommandHelper.mergeCommandNode(
                    clientDispatcher.getRoot(),
                    mergedRoot,
                    mapping,
                    node -> true,
                    node -> (ArgumentBuilder) node.createBuilder());

            CommandDispatcher<ISuggestionProvider> mergedDispatcher = new CommandDispatcher<>(mergedRoot);
            Suggestions suggestions = mergedDispatcher
                    .getCompletionSuggestions(mergedDispatcher.parse("foo ", provider), 4)
                    .join();
            assertEquals(List.of("level4"), suggestions.getList().stream().map(Suggestion::getText).toList());
        }
        finally
        {
            instanceField.set(null, previous);
        }
    }

    @Test
    void nativeClientCommandsRequireLeadingSlash()
    {
        assertNull(ClientCommandManager.normalizeClientCommandInput(null));
        assertNull(ClientCommandManager.normalizeClientCommandInput(""));
        assertNull(ClientCommandManager.normalizeClientCommandInput("man"));
        assertNull(ClientCommandManager.normalizeClientCommandInput("man hello"));
        assertNull(ClientCommandManager.normalizeClientCommandInput(" man hello "));
        assertEquals("man", ClientCommandManager.normalizeClientCommandInput("/man"));
        assertEquals("man hello ", ClientCommandManager.normalizeClientCommandInput(" /man hello "));
    }

    @Test
    void builtInManYieldsOnlyWhenServerDefinesIt()
    {
        RootCommandNode<ISuggestionProvider> serverRoot = new RootCommandNode<>();
        assertFalse(ClientCommandManager.shouldYieldBuiltInManToServer("man", null));
        assertFalse(ClientCommandManager.shouldYieldBuiltInManToServer("man", serverRoot));
        assertFalse(ClientCommandManager.shouldYieldBuiltInManToServer("other", serverRoot));

        serverRoot.addChild(LiteralArgumentBuilder.<ISuggestionProvider>literal("man").build());
        assertTrue(ClientCommandManager.shouldYieldBuiltInManToServer("man", serverRoot));
        assertFalse(ClientCommandManager.shouldYieldBuiltInManToServer("other", serverRoot));
    }
}
