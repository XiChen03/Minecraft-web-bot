package com.xingyuebot.bot;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Common interface for QQBotClient and NapCatClient. */
public interface BotClient {
    boolean isConnected();
    void connect();
    void disconnect();
    void stop();
    void sendGroupMessage(String groupOpenId, String message);
    void sendGroupMessage(String groupOpenId, String message, String msgId, String eventId);
    void sendC2CMessage(String userOpenId, String message);
    void setOnGroupMessage(Consumer<?> listener);
    void setOnC2CMessage(Consumer<?> listener);
    void setOnConnectionChange(Consumer<Boolean> listener);
    default String fetchMessageContent(String groupOpenId, String msgId) { return ""; }
    default String fetchNickname(String groupOpenId, String memberOpenId) { return ""; }
    default String fetchQQNumber(String groupOpenId, String memberOpenId) { return ""; }
    default void kickMember(String groupOpenId, String memberOpenId) {}
    default Set<String> getKnownGroupIds() { return Set.of(); }
    default Set<String> getKnownMemberIds() { return Set.of(); }
    default String getBotMemberOpenId() { return ""; }
}