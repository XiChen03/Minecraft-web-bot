package com.xingyuebot.bot;

import java.util.List;

/** Shared event classes used by both QQBotClient and NapCatClient. */
public class BotEvent {
    public static class GroupMessageEvent {
        public final String groupOpenId;
        public final String memberOpenId;
        public final String nickname;
        public final String content;
        public final String msgId;
        public final boolean isAtMessage;
        public final List<String> attachments;
        public final String replyMsgId;
        public final String eventId;

        public GroupMessageEvent(String groupOpenId, String memberOpenId, String nickname,
                                 String content, String msgId, boolean isAtMessage,
                                 List<String> attachments, String replyMsgId, String eventId) {
            this.groupOpenId = groupOpenId;
            this.memberOpenId = memberOpenId;
            this.nickname = nickname;
            this.content = content;
            this.msgId = msgId;
            this.isAtMessage = isAtMessage;
            this.attachments = attachments;
            this.replyMsgId = replyMsgId;
            this.eventId = eventId;
        }
    }

    public static class C2CMessageEvent {
        public final String userOpenId;
        public final String nickname;
        public final String content;
        public final String msgId;
        public final List<String> attachments;

        public C2CMessageEvent(String userOpenId, String nickname, String content,
                               String msgId, List<String> attachments) {
            this.userOpenId = userOpenId;
            this.nickname = nickname;
            this.content = content;
            this.msgId = msgId;
            this.attachments = attachments;
        }
    }
}