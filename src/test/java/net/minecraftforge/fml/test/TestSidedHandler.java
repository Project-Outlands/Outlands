package net.minecraftforge.fml.test;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixer;
import net.minecraftforge.common.util.CompoundDataFixer;
import net.minecraftforge.fml.common.IFMLSidedHandler;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.StartupQuery;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.network.handshake.NetworkDispatcher;
import net.minecraftforge.fml.relauncher.Side;

import net.minecraft.network.INetHandler;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.client.CPacketClientSettings;
import net.minecraft.util.IThreadListener;

public class TestSidedHandler implements IFMLSidedHandler
{
    private final CompoundDataFixer dataFixer = new CompoundDataFixer(new DataFixer(1343));

    @Override
    public List<String> getAdditionalBrandingInformation()
    {
        return Collections.emptyList();
    }

    @Override
    public Side getSide()
    {
        return Side.SERVER;
    }

    @Override
    public void haltGame(String message, Throwable exception)
    {
        throw new AssertionError(message, exception);
    }

    @Override
    public void showGuiScreen(Object clientGuiElement)
    {
    }

    @Override
    public void queryUser(StartupQuery query)
    {
    }

    @Override
    public void beginServerLoading(MinecraftServer server)
    {
    }

    @Override
    public void finishServerLoading()
    {
    }

    @Override
    public File getSavesDirectory()
    {
        return new File(".");
    }

    @Override
    public MinecraftServer getServer()
    {
        return null;
    }

    @Override
    public boolean isDisplayCloseRequested()
    {
        return false;
    }

    @Override
    public boolean shouldServerShouldBeKilledQuietly()
    {
        return false;
    }

    @Override
    public void addModAsResource(ModContainer container)
    {
    }

    @Override
    public String getCurrentLanguage()
    {
        return "en_us";
    }

    @Override
    public void serverStopped()
    {
    }

    @Override
    public NetworkManager getClientToServerNetworkManager()
    {
        return null;
    }

    @Override
    public INetHandler getClientPlayHandler()
    {
        return null;
    }

    @Override
    public void fireNetRegistrationEvent(EventBus bus, NetworkManager manager, Set<String> channelSet, String channel, Side side)
    {
    }

    @Override
    public boolean shouldAllowPlayerLogins()
    {
        return true;
    }

    @Override
    public void allowLogins()
    {
    }

    @Override
    public IThreadListener getWorldThread(INetHandler net)
    {
        return null;
    }

    @Override
    public void processWindowMessages()
    {
    }

    @Override
    public String stripSpecialChars(String message)
    {
        return message;
    }

    @Override
    public void reloadRenderers()
    {
    }

    @Override
    public void fireSidedRegistryEvents()
    {
    }

    @Override
    public CompoundDataFixer getDataFixer()
    {
        return this.dataFixer;
    }

    @Override
    public boolean isDisplayVSyncForced()
    {
        return false;
    }
}
