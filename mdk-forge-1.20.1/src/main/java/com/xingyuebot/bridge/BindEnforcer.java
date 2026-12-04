package com.xingyuebot.bridge;

import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.GameType;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class BindEnforcer {
    private static final Set<String> unboundPlayers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<String, double[]> loginPositions = new ConcurrentHashMap<>();

    private static String bindHelp() {
        // 教程文案由后台「绑定验证提示 → 未绑定玩家」配置，{prefix} 为指令前缀
        return BindPrompts.tutorialGame(null);
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!Config.forceBindEnabled) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        String name = player.getName().getString();

        if (XingyueBot.bindManager != null && XingyueBot.bindManager.isPlayerBound(name)) {
            unboundPlayers.remove(name);
            return;
        }

        unboundPlayers.add(name);
        loginPositions.put(name, new double[]{player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot()});
        String help = bindHelp();
        if (help != null && !help.isBlank()) {
            player.sendSystemMessage(Component.literal(help));
            player.sendSystemMessage(Component.literal("§c━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        }
    }

    @SubscribeEvent
    public void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        String name = event.getEntity().getName().getString();
        unboundPlayers.remove(name);
        loginPositions.remove(name);
    }

    @SubscribeEvent
    public void onCommand(CommandEvent event) {
        if (!Config.forceBindEnabled) return;
        if (!(event.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer player)) return;
        String name = player.getName().getString();
        if (!unboundPlayers.contains(name)) return;
        String command = event.getParseResults().getReader().getString();
        if (command.startsWith("xingyue") || command.startsWith("bind")) return;
        event.setCanceled(true);
        player.sendSystemMessage(Component.literal("§c请先完成QQ绑定！允许的指令: §e/xingyue bind <QQ号>"));
    }

    @SubscribeEvent
    public void onPlayerChat(ServerChatEvent event) {
        if (!Config.forceBindEnabled) return;
        String name = event.getPlayer().getName().getString();
        if (!unboundPlayers.contains(name)) return;
        event.setCanceled(true);
        event.getPlayer().sendSystemMessage(Component.literal("§c请先完成QQ绑定后再聊天！使用 §e/xingyue bind <QQ号> §c绑定"));
    }

    @SubscribeEvent
    public void onPlayerTick(LivingEvent.LivingTickEvent event) {
        if (!Config.forceBindEnabled) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (player.tickCount % 10 != 0) return;
        String name = player.getName().getString();

        // 在 unbound 列表中的玩家
        if (unboundPlayers.contains(name)) {
            // 检查是否已绑定
            if (XingyueBot.bindManager != null && XingyueBot.bindManager.isPlayerBound(name)) {
                unboundPlayers.remove(name);
                loginPositions.remove(name);
                player.removeEffect(MobEffects.BLINDNESS);
                player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
                player.setGameMode(GameType.SURVIVAL);
                player.sendSystemMessage(Component.literal("§a✅ 绑定成功！感谢你的配合，祝你游戏愉快！"));
                return;
            }
            // 未绑定效果
            player.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 200, 2, false, false));
            player.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 200, 5, false, false));
            player.setGameMode(GameType.ADVENTURE);
            // 传送
            double[] pos = loginPositions.get(name);
            if (pos != null) {
                double dx = Math.abs(player.getX() - pos[0]);
                double dz = Math.abs(player.getZ() - pos[2]);
                if (dx > 0.3 || dz > 0.3) {
                    player.teleportTo(pos[0], pos[1], pos[2]);
                    player.setYRot((float) pos[3]);
                    player.setXRot((float) pos[4]);
                }
            }
            player.setDeltaMovement(0, 0, 0);
            if (player.tickCount % 100 == 0) {
                player.sendSystemMessage(Component.literal("§c⚠ 你还没有绑定QQ！请按上方提示完成绑定"));
            }
            // 左下角（动作栏）常驻提示，文案后台可配；留空则不显示
            String bar = BindPrompts.actionbarGame(name);
            if (bar != null && !bar.isBlank()) {
                player.displayClientMessage(Component.literal(bar), true);
            }
            return;
        }

        // 不在 unbound 列表中的玩家：如果已绑定但仍有负面效果，清理
        if (player.hasEffect(MobEffects.BLINDNESS) || player.hasEffect(MobEffects.MOVEMENT_SLOWDOWN)) {
            if (XingyueBot.bindManager != null && XingyueBot.bindManager.isPlayerBound(name)) {
                player.removeEffect(MobEffects.BLINDNESS);
                player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
                player.setGameMode(GameType.SURVIVAL);
            }
        }
    }

    public static void onBound(String playerName) {
        unboundPlayers.remove(playerName);
        loginPositions.remove(playerName);
    }

    public static void onUnbound(String playerName) {
        if (Config.forceBindEnabled) {
            unboundPlayers.add(playerName);
        }
    }

    public static boolean isUnbound(String playerName) {
        return unboundPlayers.contains(playerName);
    }
}