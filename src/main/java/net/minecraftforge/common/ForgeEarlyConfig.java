package net.minecraftforge.common;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;
import net.minecraftforge.fml.common.FMLLog;
import zone.rong.mixinbooter.Tags;

/**
 * Settings the game needs before or during startup: the SDL window, the OpenGL context, input handling, render
 * backend selection, caches and mod discovery.
 *
 * <p>These live in {@code config/forge.cfg} under {@code [early]} and {@code [cache]}: the same file and the same
 * {@link Configuration} instance that {@link ForgeModContainer} owns. That is why this class does not carry
 * {@code @Config}: the classic {@code config.get(...)} API is what keeps one object as the only writer.
 *
 * <p>{@link #loadEarly(File)} is called from {@code FMLLaunchHandler.setupHome} before {@code LibraryManager.setup}
 * and before the window is created. It registers the properties and fills the fields but never saves; the file's
 * other sections only need their comments re-applied by {@code ForgeModContainer.syncConfig} before the first save.
 */
public final class ForgeEarlyConfig
{
    private static final String CATEGORY = "early";
    private static final String CACHE_CATEGORY = "cache";
    private static final String WINDOWS_STYLES = CATEGORY + ".modern_windows_styles";

    private static final String[] DEFAULT_LOADING_PLUGIN_BLACKLIST = new String[] {
            "com.cleanroommc.configanytime.ConfigAnytimePlugin",
            "zone.rong.mixinbooter.MixinBooterPlugin",
            "ilib.asm.Loader",
            "org.dimdev.jeid.JEIDLoadingPlugin",
            "lain.mods.skins.init.forge.asm.Plugin",
            "advancedshader.core.Core",
            "net.shadowfacts.forgelin.preloader.ForgelinPlugin",
            "com.cleanroommc.relauncher.CleanroomEntrypoint",
    };

    // Everything below is read directly by the patched LWJGL classes and the discovery code. Keep the names stable:
    // they are the runtime cache, not the config keys (the keys are the strings passed to config.get below).

    public static int openglVersionMajor = 4;
    public static int openglVersionMinor = 6;
    public static boolean openglCompatProfile = true;

    public static boolean openglDebugContext = false;
    public static boolean openglSrgbContext = false;
    public static boolean openglDoubleBuffer = true;
    public static boolean openglContextNoError = false;

    public static boolean windowStartMaximized = false;
    public static boolean windowStartIconified = false;
    public static boolean windowCentered = true;
    public static boolean windowDecorated = true;
    public static boolean scaleFramebuffer = true;

    public static String linuxVideoDriver = "auto";

    public static boolean imeAvailableInGui = false;

    public static boolean inputInvertWheel = false;
    public static double inputScrollSpeed = 1.0D;
    public static boolean inputCtrlAltText = false;
    public static boolean inputAltGrEscapeCodes = false;
    public static boolean inputKeybindAllMatching = true;
    public static final String[] DEFAULT_COMMAND_HISTORY_IGNORED_COMMANDS = new String[] {
            "l", "login", "log",
            "reg", "register",
            "cp", "changepass", "changepassword", "passwd", "password",
            "auth", "authme", "2fa", "totp",
            "msg", "tell", "w", "whisper", "r", "reply", "pm", "dm", "mail"
    };

    public static boolean commandCompletion = false;
    /** Render backend id, or {@code auto} to probe the registered candidates. */
    public static String renderBackend = "auto";
    public static boolean commandGhostText = true;
    public static GhostTextMode commandGhostTextMode = GhostTextMode.COMMANDS_ONLY;
    public static GhostAcceptKey commandGhostAcceptKey = GhostAcceptKey.RIGHT;
    public static boolean commandFuzzyMatching = true;
    public static boolean commandSegmentFolding = true;
    public static boolean commandHistoryPrivacyFilter = true;
    public static String[] commandHistoryIgnoredCommands = DEFAULT_COMMAND_HISTORY_IGNORED_COMMANDS.clone();
    public static boolean commandHistoryShared = false;
    public static boolean commandHistoryPersist = true;
    public static SuggestionStyle commandSuggestionStyle = SuggestionStyle.MODERN;
    public static int commandMaxVisibleSuggestions = 10;
    public static int commandSuggestionOpacity = 80;

    public static boolean ignoreScanCache = false;
    public static ModScanDepth modScanDepth = ModScanDepth.FLAT;
    /** Whether a library bundled inside a mod jar is stored in the directory shared by every instance. */
    public static boolean sharedBundledLibraries = true;

    /** Optional overrides for the instance and user cache roots. Empty uses the default location. */
    public static String instanceCacheRoot = "";
    public static String globalCacheRoot = "";

    public static boolean customBuiltInModVersion = false;
    public static String configAnytimeVersion = "3.0";
    public static String mixinBooterVersion = Tags.VERSION;

    public static String[] loadingPluginBlacklist = DEFAULT_LOADING_PLUGIN_BLACKLIST.clone();

    public static ModernWindowsStyles modernWindowsStyles = new ModernWindowsStyles();

    /** When inline ghost autosuggestions are active in chat. */
    public enum GhostTextMode
    {
        OFF,
        COMMANDS_ONLY,
        ALWAYS
    }

    /** Which key accepts inline ghost autosuggestions. */
    public enum GhostAcceptKey
    {
        RIGHT,
        TAB,
        BOTH
    }

    /** Visual density preset for the command suggestion popup. */
    public enum SuggestionStyle
    {
        MODERN,
        COMPACT,
        CLASSIC
    }

    /** How deeply the mods directory is searched for jars. */
    public enum ModScanDepth
    {
        /** Only jars directly in {@code mods/} and {@code mods/<mcversion>/}. The historical behaviour. */
        FLAT,
        /** Also jars one directory deeper, so packs can group files: {@code mods/thaumcraft/addons.jar}. */
        ONE_LEVEL
    }

    public static class ModernWindowsStyles
    {
        public boolean useImmersiveDarkMode = true;
        public int systemBackdropType;
        public int windowCorner;
        public boolean useDefaultBorder = true;
        public boolean hideWindowBorder;
        public int borderColor;
        public boolean useDefaultCaption = true;
        public int captionColor;
        public boolean useDefaultText = true;
        public int textColor;
        public boolean updateWindowsTaskbarProgress = true;
        public boolean disableFlashAfterLoaded = false;
    }

    private static boolean loaded;

    private ForgeEarlyConfig() {}

    private static String comment(String... lines)
    {
        return String.join("\n", lines);
    }

    /**
     * Reads the {@code [early]} section of {@code forge.cfg}. Must run before {@code LibraryManager.setup} and
     * {@code Display.create}: it is the only chance to apply {@code modScanDepth}, the loading-plugin blacklist and the
     * window/OpenGL settings for this launch.
     */
    public static void loadEarly(File configDir)
    {
        if (loaded)
            return;
        loaded = true;
        sync(ForgeConfig.get(configDir), false);
    }

    /** Registers/reads the {@code [early]} properties. Saves only when {@code save} is set and something changed. */
    public static void sync(Configuration cfg, boolean save)
    {
        List<String> order = new ArrayList<>();
        Property p;

        p = cfg.get(CATEGORY, "openglVersionMajor", 4,
                "OpenGL major version requested when creating the game context; 2-4 are supported.", 2, 4);
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        openglVersionMajor = p.getInt(4);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "openglVersionMinor", 6,
                "OpenGL minor version requested when creating the game context; 0-6 are supported (clamped to the major version).", 0, 6);
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        openglVersionMinor = p.getInt(6);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "openglCompatProfile", true,
                "Use the compatibility profile instead of the core profile when the driver supports both.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        openglCompatProfile = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "openglDebugContext", false,
                "Enable KHR_debug in the OpenGL context for advanced debugging capabilities.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        openglDebugContext = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "openglSrgbContext", false,
                "Make the framebuffer use the sRGB color space.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        openglSrgbContext = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "openglDoubleBuffer", true,
                "Make the framebuffer double-buffered (will cause visual artifacts if disabled).");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        openglDoubleBuffer = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "openglContextNoError", false,
                "Enable GL_KHR_no_error for faster driver code, at the cost of hiding memory corruption caused by OpenGL errors.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        openglContextNoError = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "windowStartMaximized", false,
                "Start the game window maximized.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        windowStartMaximized = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "windowStartIconified", false,
                "Start the game window minimized (created hidden).");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        windowStartIconified = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "windowCentered", true,
                "Center the game window on the primary display.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        windowCentered = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "windowDecorated", true,
                "Should the window have decorations (titlebar, border, close button).");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        windowDecorated = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "scaleFramebuffer", true,
                "Create a high pixel density window so the framebuffer follows the OS content scale.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        scaleFramebuffer = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "linuxVideoDriver", "auto", comment(
                "Linux-only - which SDL video driver to use: 'auto', 'x11' or 'wayland'.",
                "'auto' picks the Wayland driver whenever the session has a Wayland compositor, and leaves the choice",
                "to SDL (X11/XWayland included) otherwise. Text input, IME candidates and fractional scale work on",
                "either driver; 'x11' stays useful for compositor bugs and X-only capture tools.",
                "The SDL_VIDEO_DRIVER environment variable still overrides this setting."));
        p.setValidValues(new String[] { "auto", "x11", "wayland" });
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        linuxVideoDriver = p.getString();
        order.add(p.getName());

        p = cfg.get(CATEGORY, "imeAvailableInGui", false, comment(
                "Keep SDL's text input session open whenever a GUI screen is open, instead of only while a text field",
                "has focus. This is a compatibility escape hatch for modded screens with custom text widgets: an open",
                "session also lets the operating system's input method consume keys on GUIs that do not accept text.",
                "Leave this disabled for on-demand blocking; Ctrl+Space can still open the session on a specific screen."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        imeAvailableInGui = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "inputInvertWheel", false,
                "Invert the mouse wheel direction.");
        p.setLanguageKey("forge.configgui.early." + p.getName());
        inputInvertWheel = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "inputScrollSpeed", 1.0D,
                "Multiplier applied to mouse wheel scrolling.");
        p.setLanguageKey("forge.configgui.early." + p.getName());
        inputScrollSpeed = p.getDouble(1.0D);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "inputCtrlAltText", false,
                "Allow text character input when Ctrl+Left Alt are pressed (disables special escape code handling for this key combination).");
        p.setLanguageKey("forge.configgui.early." + p.getName());
        inputCtrlAltText = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "inputAltGrEscapeCodes", false,
                "Allow AltGr use in Ctrl+key special key combinations (disables text character input handling when AltGr is pressed).");
        p.setLanguageKey("forge.configgui.early." + p.getName());
        inputAltGrEscapeCodes = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "inputKeybindAllMatching", true, comment(
                "When several bindings share a key and match equally well, fire all of them instead of only the first.",
                "Off restores the older behaviour, which some mods rely on when they bind a key that another mod already uses."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        inputKeybindAllMatching = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandCompletion", false, comment(
                "Enable modern command completions, ghost text and argument highlighting.",
                "Vanilla Tab completion remains available when this is disabled."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandCompletion = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "renderBackend", "auto", comment(
                "Render backend id, or auto to probe the registered candidates.",
                "This is read before the SDL window is created, because OpenGL and Vulkan window flags are mutually exclusive.",
                "Changing it requires a restart."));
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        renderBackend = p.getString().trim();
        if (renderBackend.isEmpty()) {
            renderBackend = "auto";
            p.setValue("auto");
        }
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandGhostText", true, comment(
                "Show Fish/Zsh-style inline ghost text predictions at the end of the input field.",
                "Press the configured commandGhostAcceptKey at the end of the line to accept."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandGhostText = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandGhostTextMode", "COMMANDS_ONLY", comment(
                "Scope of inline ghost autosuggestions in chat: OFF, COMMANDS_ONLY, or ALWAYS.",
                "COMMANDS_ONLY (default) predicts only for commands starting with '/'; ALWAYS also predicts regular chat messages from history."));
        p.setValidValues(new String[] { "OFF", "COMMANDS_ONLY", "ALWAYS" });
        p.setLanguageKey("forge.configgui.early." + p.getName());
        try
        {
            commandGhostTextMode = GhostTextMode.valueOf(p.getString().trim().toUpperCase(Locale.ENGLISH));
        }
        catch (IllegalArgumentException e)
        {
            commandGhostTextMode = GhostTextMode.COMMANDS_ONLY;
        }
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandGhostAcceptKey", "RIGHT", comment(
                "Key used to accept inline ghost autosuggestions at the end of the line: RIGHT, TAB, or BOTH.",
                "RIGHT (default) uses Right Arrow (Ctrl+Right for one word); TAB accepts ghost text when no menu item is selected."));
        p.setValidValues(new String[] { "RIGHT", "TAB", "BOTH" });
        p.setLanguageKey("forge.configgui.early." + p.getName());
        try
        {
            commandGhostAcceptKey = GhostAcceptKey.valueOf(p.getString().trim().toUpperCase(Locale.ENGLISH));
        }
        catch (IllegalArgumentException e)
        {
            commandGhostAcceptKey = GhostAcceptKey.RIGHT;
        }
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandFuzzyMatching", true, comment(
                "Allow Zsh-style substring, word-boundary and acronym matching (e.g. 'dsw' -> 'minecraft:diamond_sword').",
                "Disable to use strict prefix matching only (useful in very large modpacks)."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandFuzzyMatching = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandSegmentFolding", true, comment(
                "Fold long hierarchical resource IDs (separated by '/' or '.') segment-by-segment when many entries match.",
                "Press Tab to expand one level at a time, similar to Zsh path completion."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandSegmentFolding = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandHistoryPrivacyFilter", true, comment(
                "Exclude commands listed in commandHistoryIgnoredCommands from command history and ghost predictions."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandHistoryPrivacyFilter = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandHistoryIgnoredCommands", DEFAULT_COMMAND_HISTORY_IGNORED_COMMANDS, comment(
                "Command names (without leading '/') excluded from history and ghost predictions when commandHistoryPrivacyFilter is enabled.",
                "Remove entries (e.g. msg, tell) if you want to keep them in history, or add server-specific auth commands."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandHistoryIgnoredCommands = p.getStringList();
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandHistoryShared", false, comment(
                "Share command completion history across different worlds and multiplayer servers.",
                "When false (default), each world/server keeps an isolated history scope."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandHistoryShared = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandHistoryPersist", true, comment(
                "Persist non-sensitive command history to disk across game restarts."));
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandHistoryPersist = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandSuggestionStyle", "MODERN", comment(
                "Visual style of the command suggestion popup: MODERN, COMPACT, or CLASSIC.",
                "MODERN shows tooltips and highlight bars; COMPACT uses tighter rows without tooltips; CLASSIC mimics vanilla Brigadier."));
        p.setValidValues(new String[] { "MODERN", "COMPACT", "CLASSIC" });
        p.setLanguageKey("forge.configgui.early." + p.getName());
        try
        {
            commandSuggestionStyle = SuggestionStyle.valueOf(p.getString().trim().toUpperCase(Locale.ENGLISH));
        }
        catch (IllegalArgumentException e)
        {
            commandSuggestionStyle = SuggestionStyle.MODERN;
        }
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandMaxVisibleSuggestions", 10, comment(
                "Maximum number of visible rows in the command suggestion popup (3-20)."), 3, 20);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandMaxVisibleSuggestions = Math.clamp(p.getInt(10), 3, 20);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "commandSuggestionOpacity", 80, comment(
                "Background opacity percentage of the command suggestion popup (0-100)."), 0, 100);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        commandSuggestionOpacity = Math.clamp(p.getInt(80), 0, 100);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "ignoreScanCache", false,
                "Ignore the annotation scan cache, reparse every jar and write the records again.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        ignoreScanCache = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "modScanDepth", "FLAT", comment(
                "How deeply to search the mods directory: FLAT or ONE_LEVEL.",
                "FLAT (default) reads only mods/*.jar and mods/<mcversion>/*.jar.",
                "ONE_LEVEL also reads mods/*/*.jar, so files can be grouped into folders.",
                "Directory names are labels only: they never affect load order or how a jar is treated."));
        p.setValidValues(new String[] { "FLAT", "ONE_LEVEL" });
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        try
        {
            modScanDepth = ModScanDepth.valueOf(p.getString().trim().toUpperCase(Locale.ENGLISH));
        }
        catch (IllegalArgumentException e)
        {
            FMLLog.log.warn("Unknown modScanDepth '{}', expected FLAT or ONE_LEVEL; using FLAT.", p.getString());
            modScanDepth = ModScanDepth.FLAT;
            p.setValue("FLAT");
        }
        order.add(p.getName());

        p = cfg.get(CATEGORY, "sharedBundledLibraries", true, comment(
                "Store a library bundled inside a mod jar in one directory outside the instance, shared by every instance.",
                "Off unpacks it next to the mods instead, as it has always been done."));
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        sharedBundledLibraries = p.getBoolean(true);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "customBuiltInModVersion", false,
                "Report the configured versions for the bundled MixinBooter and ConfigAnytime containers.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        customBuiltInModVersion = p.getBoolean(false);
        order.add(p.getName());

        p = cfg.get(CATEGORY, "configAnytimeVersion", "3.0",
                "Version reported by the built-in ConfigAnytime container when customBuiltInModVersion is enabled.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        configAnytimeVersion = p.getString();
        order.add(p.getName());

        p = cfg.get(CATEGORY, "mixinBooterVersion", Tags.VERSION,
                "Version reported by the built-in MixinBooter container when customBuiltInModVersion is enabled.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        mixinBooterVersion = p.getString();
        order.add(p.getName());

        p = cfg.get(CATEGORY, "loadingPluginBlacklist", DEFAULT_LOADING_PLUGIN_BLACKLIST, comment(
                "Mods in this list have one or more of the problems below:",
                "- Integrated into Outlands so it must not be loaded from mods",
                "- Too invasive or hacky to be patchable",
                "- Have a better replacement (e.g. JEID vs REID)"));
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early." + p.getName());
        loadingPluginBlacklist = p.getStringList();
        order.add(p.getName());

        cfg.setCategoryLanguageKey(CATEGORY, "forge.configgui.ctgy.forgeEarlyConfig");
        cfg.setCategoryPropertyOrder(CATEGORY, order);

        List<String> styleOrder = new ArrayList<>();

        p = cfg.get(WINDOWS_STYLES, "useImmersiveDarkMode", true,
                "Enable immersive dark mode, following the Windows theme settings.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.useImmersiveDarkMode = p.getBoolean(true);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "systemBackdropType", 0,
                "Backdrop type [0:auto 1:none 2:mica 3:acrylic 4:tabbed].");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.systemBackdropType = p.getInt(0);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "windowCorner", 0,
                "Window corner type [0:default 1:do_not_round 2:round 3:round_small].");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.windowCorner = p.getInt(0);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "useDefaultBorder", true,
                "Use the default window border.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.useDefaultBorder = p.getBoolean(true);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "hideWindowBorder", false,
                "Hide the window border.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.hideWindowBorder = p.getBoolean(false);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "borderColor", 0,
                "Window border color [RGB hex in int].");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.borderColor = p.getInt(0);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "useDefaultCaption", true,
                "Use the default window caption color.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.useDefaultCaption = p.getBoolean(true);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "captionColor", 0,
                "Window caption color [RGB hex in int].");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.captionColor = p.getInt(0);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "useDefaultText", true,
                "Use the default window text color.");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.useDefaultText = p.getBoolean(true);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "textColor", 0,
                "Window text color [RGB hex in int].");
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.textColor = p.getInt(0);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "updateWindowsTaskbarProgress", true,
                "Use the Outlands taskbar progress bar while the game loads.");
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.updateWindowsTaskbarProgress = p.getBoolean(true);
        styleOrder.add(p.getName());

        p = cfg.get(WINDOWS_STYLES, "disableFlashAfterLoaded", false,
                "Do not flash the taskbar when loading finishes.");
        p.setLanguageKey("forge.configgui.early.modern_windows_styles." + p.getName());
        modernWindowsStyles.disableFlashAfterLoaded = p.getBoolean(false);
        styleOrder.add(p.getName());

        cfg.setCategoryLanguageKey(WINDOWS_STYLES, "forge.configgui.early.modern_windows_styles");
        cfg.setCategoryPropertyOrder(WINDOWS_STYLES, styleOrder);

        List<String> cacheOrder = new ArrayList<>();
        p = cfg.get(CACHE_CATEGORY, "instanceRoot", "", comment(
                "Optional override for the instance cache root. Empty uses <gameDir>/.outlands/cache."));
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui." + CACHE_CATEGORY + "." + p.getName());
        instanceCacheRoot = p.getString().trim();
        cacheOrder.add(p.getName());

        p = cfg.get(CACHE_CATEGORY, "globalRoot", "", comment(
                "Optional override for the user cache root. Empty uses the operating system's cache directory."));
        p.setRequiresMcRestart(true);
        p.setLanguageKey("forge.configgui." + CACHE_CATEGORY + "." + p.getName());
        globalCacheRoot = p.getString().trim();
        cacheOrder.add(p.getName());
        cfg.setCategoryLanguageKey(CACHE_CATEGORY, "forge.configgui.ctgy.forgeCacheConfig");
        cfg.setCategoryPropertyOrder(CACHE_CATEGORY, cacheOrder);

        if (save && cfg.hasChanged())
            cfg.save();
    }

    /** Test seam: allows a test to point the next {@link #loadEarly(File)} at a different directory. */
    static void resetForTesting()
    {
        loaded = false;
        renderBackend = "auto";
        instanceCacheRoot = "";
        globalCacheRoot = "";
    }
}
