package com.xingyuebot;

import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;

/**
 * 星玥Bot NeoForge 入口：在 MC 服务端进程内拉起整套独立版机器人服务
 * （Web 服务器、QQ/NapCat 客户端、博客/图床/文件库/皮肤站、RCON 桥）。
 */
@Mod(NeoForgeBootstrap.MODID)
public class NeoForgeBootstrap {
    public static final String MODID = "xingyuebot";
    private static final Logger LOGGER = LogUtils.getLogger();

    public NeoForgeBootstrap(IEventBus modEventBus) {
        modEventBus.addListener(this::commonSetup);
        NeoForge.EVENT_BUS.register(this);
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            Config.load();
            XingyueBot.startServices();
        });
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        try {
            com.xingyuebot.bot.MemberCache.shutdown();
        } catch (Exception ignored) {}
        XingyueBot.stopServices();
        LOGGER.info("XingyueBot services stopped");
    }
}