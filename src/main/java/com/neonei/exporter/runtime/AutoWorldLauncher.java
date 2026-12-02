package com.neonei.exporter.runtime;

import cpw.mods.fml.common.FMLLog;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

import java.io.File;

public final class AutoWorldLauncher {
    private final String folderName;
    private int menuTicks;
    private boolean triggered;

    public AutoWorldLauncher(String folderName) {
        this.folderName = folderName;
        triggered = !folderName.matches("[a-zA-Z0-9_-]{1,64}");
        if (triggered) FMLLog.warning("NeoNEI Exporter ignored invalid neonei.autoWorld folder name: %s", folderName);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (triggered || event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        boolean mainMenu = mc.currentScreen instanceof GuiMainMenu
                || (mc.currentScreen != null && "lumien.custommainmenu.gui.GuiCustom".equals(mc.currentScreen.getClass().getName()));
        if (mc.theWorld != null || !mainMenu) return;
        if (menuTicks++ < 20) return;
        triggered = true;
        WorldSettings settings = new File(mc.mcDataDir, "saves/" + folderName).isDirectory() ? null
                : new WorldSettings(0L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT);
        mc.launchIntegratedServer(folderName, folderName, settings);
    }
}
