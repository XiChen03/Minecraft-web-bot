package com.xingyuebot;

import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

/**
 * 星玥Bot Forge 入口：在 MC 服务端进程内拉起整套独立版机器人服务
 * （Web 服务器、QQ/NapCat 客户端、博客/图床/文件库/皮肤站、RCON 桥）。
 */
@Mod(ForgeBootstrap.MODID)
public class ForgeBootstrap {
    public static final String MODID = "xingyuebot";
    private static final Logger LOGGER = LogUtils.getLogger();

    public ForgeBootstrap(FMLJavaModLoadingContext context) {
        context.getModEventBus().addListener(this::commonSetup);
        MinecraftForge.EVENT_BUS.register(this);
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
