package com.xingyuebot.web;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class MessageBuffer {
    private static final int MAX = 500;
    private final List<MessageEntry> messages = new ArrayList<>();
    private long nextId = 1;

    public static class MessageEntry {
        public final long id;
        public final String time;
        public final String direction;
        public final String nickname;
        public final String content;

        public MessageEntry(long id, String time, String direction, String nickname, String content) {
            this.id = id;
            this.time = time;
            this.direction = direction;
            this.nickname = nickname;
            this.content = content;
        }
    }

    public synchronized void add(String direction, String nickname, String content) {
        String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        messages.add(new MessageEntry(nextId++, time, direction, nickname, content));
        if (messages.size() > MAX) messages.remove(0);
    }

    public synchronized List<MessageEntry> getSince(long lastId) {
        List<MessageEntry> result = new ArrayList<>();
        for (MessageEntry m : messages) {
            if (m.id > lastId) result.add(m);
        }
        return result;
    }
}
