package net.minecraftforge.client.render.font;

import com.mojang.authlib.properties.PropertyMap;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiIngame;
import net.minecraft.client.gui.GuiNewChat;
import net.minecraft.client.main.GameConfiguration;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.SimpleResource;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Session;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

import static org.junit.jupiter.api.Assertions.*;

@RunWith(ForgeTestRunner.class)
public class FontRenderersTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();

    @Test public void switchesReloadsCancelsAndReleasesThroughPublicApi() {
        TestClient client = new TestClient(directory.getRoot());
        var created = new ArrayList<TestFont>();
        ResourceLocation custom = new ResourceLocation("test", "custom");
        ResourceLocation alternate = new ResourceLocation("test", "alternate");
        FontRendererFactory factory = (settings, texture, textures, unicode) -> {
            TestFont font = new TestFont(settings, texture, textures, unicode);
            created.add(font);
            return font;
        };
        for (FontRole role : FontRole.values()) {
            FontRenderers.register(role, custom, "test.font", factory);
            FontRenderers.register(role, alternate, "test.alternate", factory);
        }
        var preferred = new ResourceLocation("test", "preferred");
        FontRenderers.register(FontRole.ENCHANTING, preferred, "preferred", FontRenderer::new, 100);
        var changes = new ArrayList<FontRendererChangedEvent>();
        IEventListener observer = event -> changes.add((FontRendererChangedEvent) event);
        MinecraftForge.EVENT_BUS.addListener(FontRendererChangedEvent.class, EventPriority.NORMAL, observer, null);
        try {
            client.fontRenderer = FontRenderers.initialize(FontRole.DEFAULT);
            client.standardGalacticFontRenderer = FontRenderers.initialize(FontRole.ENCHANTING);
            assertEquals(preferred, FontRenderers.activeId(FontRole.ENCHANTING));
            FontRenderer shared = client.fontRenderer;
            ResourceLocation vanilla = FontRenderers.activeId(FontRole.DEFAULT);
            long version = FontRenderers.layoutVersion(shared);
            TestHud hud = new TestHud(client);
            client.ingameGUI = hud;

            var cancelled = FontRenderers.select(FontRole.DEFAULT, custom);
            assertTrue(cancelled.cancel(false));
            FontRenderers.beginFrame();
            assertTrue(created.isEmpty());
            assertEquals(vanilla, FontRenderers.activeId(FontRole.DEFAULT));
            assertEquals(version, FontRenderers.layoutVersion(shared));
            assertEquals(0, hud.chat.refreshes);

            var request = FontRenderers.select(FontRole.DEFAULT, custom);
            assertFalse(request.isDone());
            FontRenderers.beginFrame();
            request.join();
            assertEquals(1, changes.size());
            var change = changes.getFirst();
            assertEquals(vanilla, change.getPreviousId());
            assertEquals(custom, change.getCurrentId());
            assertEquals(FontRendererChangedEvent.Reason.SELECTION, change.getReason());
            TestFont first = created.getFirst();
            assertSame(shared, client.fontRenderer);
            assertEquals(custom, FontRenderers.activeId(FontRole.DEFAULT));
            assertEquals(version + 1, FontRenderers.layoutVersion(shared));
            assertEquals(first.FONT_HEIGHT, shared.FONT_HEIGHT);
            assertEquals(1, hud.chat.refreshes);
            assertSame(shared.fontRandom, first.fontRandom);

            int[] palette = shared.copyFormattingColors();
            int[] edited = palette.clone();
            edited[1] = 0xff123456;
            edited[17] = 0x345678;
            shared.setFormattingColors(edited);
            edited[1] = 0;
            assertEquals(0x123456, shared.getColorCode('1'));
            assertEquals(0x345678, first.getFormattingColor(17));
            shared.setFormattingColor(1, 0x010203);
            assertEquals(0x010203, first.getColorCode('1'));
            assertThrows(IllegalArgumentException.class, () -> shared.setFormattingColors(new int[16]));
            assertThrows(IndexOutOfBoundsException.class, () -> shared.setFormattingColor(32, 0));
            shared.resetFormattingColors();
            assertArrayEquals(palette, shared.copyFormattingColors());
            assertEquals(3.5f, FontRenderers.measure(shared, "abc"));
            assertEquals(1.5f, FontRenderers.measure(shared, 0x1f600));
            assertEquals(2, shared.sizeStringToWidth("abc", 100));
            assertEquals("ab", shared.wrapFormattedStringToWidth("abc", 100));
            first.FONT_HEIGHT = 23;
            assertEquals(23 * 3, shared.getStringWidth("abc"));
            shared.onResourceManagerReload(client.getResourceManager());
            assertEquals(first.FONT_HEIGHT, shared.FONT_HEIGHT);
            assertEquals(version + 2, FontRenderers.layoutVersion(shared));
            assertEquals(2, hud.chat.refreshes);

            var enchanting = FontRenderers.select(FontRole.ENCHANTING, custom);
            FontRenderers.beginFrame();
            enchanting.join();
            assertEquals(2, hud.chat.refreshes);

            var unchanged = FontRenderers.select(FontRole.DEFAULT, custom);
            FontRenderers.beginFrame();
            unchanged.join();
            assertEquals(2, created.size());
            assertEquals(version + 2, FontRenderers.layoutVersion(shared));

            var restored = FontRenderers.select(FontRole.DEFAULT, alternate);
            FontRenderers.beginFrame();
            restored.join();
            assertEquals(1, first.closes);
            assertEquals(3, hud.chat.refreshes);
            assertEquals(version + 3, FontRenderers.layoutVersion(shared));

            FontRenderers.invalidateLayout(FontRole.DEFAULT);
            assertEquals(FontRendererChangedEvent.Reason.METRICS, changes.getLast().getReason());
            assertEquals(version + 4, FontRenderers.layoutVersion(shared));
            assertEquals(4, hud.chat.refreshes);
            var abandoned = FontRenderers.select(FontRole.DEFAULT, custom);
            FontRenderers.shutdown();
            FontRenderers.shutdown();
            ((SwitchingFontRenderer) shared).close();
            assertTrue(abandoned.isCancelled());
            assertEquals(1, first.closes);
            assertEquals(1, created.get(1).closes);
            assertEquals(1, created.get(2).closes);
        } finally {
            MinecraftForge.EVENT_BUS.removeListener(observer);
            FontRenderers.shutdown();
        }
    }

    @Test public void previewUsesPreciseLineHeight() {
        TestClient client = new TestClient(directory.getRoot());
        TestFont font = new TestFont(client.gameSettings,
                new ResourceLocation("minecraft", "textures/font/ascii.png"), client.getTextureManager(), false);
        font.FONT_HEIGHT = 9;
        font.lineHeightOffset = 9;
        assertEquals(18, FontSelectionScreen.previewLineHeight(font));
        font.lineHeightOffset = -20;
        assertEquals(1, FontSelectionScreen.previewLineHeight(font));
    }

    private static final class TestClient extends Minecraft {
        private final IResourceManager resources = new TestResources();
        private final TextureManager textures = new TextureManager(resources) {
            @Override public void bindTexture(ResourceLocation location) {}
        };

        TestClient(File directory) {
            super(new GameConfiguration(
                    new GameConfiguration.UserInformation(new Session("FontTest", "0", "", "legacy"),
                            new PropertyMap(), new PropertyMap(), Proxy.NO_PROXY),
                    new GameConfiguration.DisplayInformation(640, 480, false, false),
                    new GameConfiguration.FolderInformation(directory, directory, directory, null),
                    new GameConfiguration.GameInformation(false, "test", "test"),
                    new GameConfiguration.ServerInformation(null, 0)));
            gameSettings = new GameSettings();
        }

        @Override public IResourceManager getResourceManager() { return resources; }
        @Override public TextureManager getTextureManager() { return textures; }
    }

    private static final class TestResources implements IResourceManager {
        @Override public Set<String> getResourceDomains() { return Set.of("minecraft"); }

        @Override public IResource getResource(ResourceLocation location) throws IOException {
            InputStream stream = FontRenderersTest.class.getResourceAsStream(
                    "/assets/" + location.getNamespace() + "/" + location.getPath());
            if (stream == null) throw new IOException("Missing test resource " + location);
            return new SimpleResource("test", location, stream, null, null);
        }

        @Override public List<IResource> getAllResources(ResourceLocation location) throws IOException {
            return List.of(getResource(location));
        }
    }

    private static final class TestFont extends FontRenderer implements AutoCloseable, PreciseFontRenderer {
        @Override public float getStringWidthFloat(String text) { return text.codePointCount(0, text.length()) + .5f; }
        @Override public float getLineHeight() { return FONT_HEIGHT + lineHeightOffset; }
        @Override public float getAscent() { return FONT_HEIGHT - 1; }
        int lineHeightOffset;
        int closes;

        TestFont(GameSettings settings, ResourceLocation texture, TextureManager textures, boolean unicode) {
            super(settings, texture, textures, unicode);
            FONT_HEIGHT = 17;
        }

        @Override public void onResourceManagerReload(IResourceManager resources) { FONT_HEIGHT++; }
        @Override public int sizeStringToWidth(String text, int width) { return 2; }
        @Override public String wrapFormattedStringToWidth(String text, int width) { return "ab"; }
        @Override public int getStringWidth(String text) { return text.length() * FONT_HEIGHT; }
        @Override public void close() { closes++; }
    }

    private static final class TestHud extends GuiIngame {
        final TestChat chat;

        TestHud(Minecraft client) {
            super(client);
            chat = new TestChat(client);
        }

        @Override public GuiNewChat getChatGUI() { return chat; }
    }

    private static final class TestChat extends GuiNewChat {
        int refreshes;

        TestChat(Minecraft client) { super(client); }
        @Override public void refreshChat() { refreshes++; }
    }
}
