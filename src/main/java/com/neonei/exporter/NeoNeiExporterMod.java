package com.neonei.exporter;

import com.neonei.exporter.capture.GameExportRunner;
import com.neonei.exporter.command.NeoNeiCommand;
import com.neonei.exporter.control.LocalHttpServer;
import com.neonei.exporter.job.ExportJobManager;
import com.neonei.exporter.runtime.AutoWorldLauncher;
import com.neonei.exporter.runtime.ClientTaskQueue;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.FMLLog;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.ClientCommandHandler;

import java.io.IOException;
import java.nio.file.Path;

@Mod(modid = "neonei_exporter", name = "NeoNEI Exporter", version = "0.1.0", acceptableRemoteVersions = "*",
        dependencies = "required-after:NotEnoughItems;after:gregtech;after:neicustomdiagram")
public final class NeoNeiExporterMod {
    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (event.getSide().isClient()) Client.start();
    }

    private static final class Client {
        private static void start() {
            Path gameDir = Minecraft.getMinecraft().mcDataDir.toPath();
            ClientTaskQueue tasks = new ClientTaskQueue();
            ExportJobManager jobs = new ExportJobManager(tasks, gameDir.resolve("neonei-exporter").resolve("dumps"));
            GameExportRunner runner = new GameExportRunner();
            jobs.registerRunner(runner);
            FMLCommonHandler.instance().bus().register(tasks);
            String autoWorld = System.getProperty("neonei.autoWorld");
            if (autoWorld != null && !autoWorld.isBlank())
                FMLCommonHandler.instance().bus().register(new AutoWorldLauncher(autoWorld));
            ClientCommandHandler.instance.registerCommand(new NeoNeiCommand(jobs));
            LocalHttpServer server = startControl(gameDir, jobs, tasks, runner);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    if (server != null) server.close();
                } catch (IOException failure) {
                    FMLLog.warning("NeoNEI Exporter could not remove its connection file: %s", failure);
                } finally {
                    jobs.close();
                }
            }, "NeoNEI export shutdown"));
        }

        private static LocalHttpServer startControl(Path gameDir, ExportJobManager jobs, ClientTaskQueue tasks,
                                                    GameExportRunner runner) {
            try {
                return new LocalHttpServer(gameDir, jobs, () -> runner.status(tasks, jobs), () -> runner.handlers(tasks),
                        () -> tasks.enqueue(() -> Minecraft.getMinecraft().shutdown()));
            } catch (IOException failure) {
                FMLLog.warning("NeoNEI Exporter could not start HTTP control: %s", failure);
                return null;
            }
        }

    }
}
