package net.minecraftforge.client.chat.suggestion;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraftforge.common.command.ISuggestionProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientCommandManagerTest
{
    @Test
    void nativeClientCommandsRequireLeadingSlash()
    {
        assertNull(ClientCommandManager.normalizeClientCommandInput(null));
        assertNull(ClientCommandManager.normalizeClientCommandInput(""));
        assertNull(ClientCommandManager.normalizeClientCommandInput("man"));
        assertNull(ClientCommandManager.normalizeClientCommandInput("man hello"));
        assertNull(ClientCommandManager.normalizeClientCommandInput(" man hello "));
        assertEquals("man", ClientCommandManager.normalizeClientCommandInput("/man"));
        assertEquals("man hello", ClientCommandManager.normalizeClientCommandInput(" /man hello "));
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
