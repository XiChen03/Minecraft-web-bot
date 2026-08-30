package com.xingyuebot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.XingyueBot;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class AiProvidersStore {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("ai_providers.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static String load() {
        try {
            Files.createDirectories(DATA_DIR);
            if (DATA_FILE.toFile().exists()) {
                String text = ConfigStore.readFileAuto(DATA_FILE);
                if (text != null) {
                    return text;
                }
            } else {
                String defaults = createDefaults();
                save(defaults);
                return defaults;
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load ai_providers.json: {}", e.getMessage());
        }
        return "{}";
    }

    private static String createDefaults() {
        JsonObject all = new JsonObject();

        JsonObject siliconflow = new JsonObject();
        siliconflow.addProperty("endpoint", "https://api.siliconflow.cn/v1/chat/completions");
        siliconflow.addProperty("model", "Pro/deepseek-ai/DeepSeek-V3.2-Exp");
        siliconflow.addProperty("apiKey", "");
        siliconflow.addProperty("systemPrompt", "你是一个友好、乐于助人的 Minecraft 服务器助手。");
        siliconflow.addProperty("temperature", 0.7);
        siliconflow.addProperty("maxTokens", 1024);
        all.add("siliconflow", siliconflow);

        JsonObject deepseek = new JsonObject();
        deepseek.addProperty("endpoint", "https://api.deepseek.com/chat/completions");
        deepseek.addProperty("model", "deepseek-v4-flash");
        deepseek.addProperty("apiKey", "");
        deepseek.addProperty("systemPrompt", "你是一个友好、乐于助人的 Minecraft 服务器助手。");
        deepseek.addProperty("temperature", 0.7);
        deepseek.addProperty("maxTokens", 1024);
        all.add("deepseek", deepseek);

        JsonObject openai = new JsonObject();
        openai.addProperty("endpoint", "https://api.openai.com/v1/chat/completions");
        openai.addProperty("model", "gpt-4o-mini");
        openai.addProperty("apiKey", "");
        openai.addProperty("systemPrompt", "你是一个友好、乐于助人的 Minecraft 服务器助手。");
        openai.addProperty("temperature", 0.7);
        openai.addProperty("maxTokens", 1024);
        all.add("openai", openai);

        JsonObject hcnsec = new JsonObject();
        hcnsec.addProperty("endpoint", "https://api.hcnsec.cn/v1/chat/completions");
        hcnsec.addProperty("model", "deepseek-v4-flash");
        hcnsec.addProperty("apiKey", "");
        hcnsec.addProperty("systemPrompt", "你是一个友好、乐于助人的 Minecraft 服务器助手。");
        hcnsec.addProperty("temperature", 0.7);
        hcnsec.addProperty("maxTokens", 1024);
        all.add("hcnsec", hcnsec);

        return GSON.toJson(all);
    }

    public static void save(String json) {
        try {
            DATA_DIR.toFile().mkdirs();
            Files.writeString(DATA_FILE, GSON.toJson(JsonParser.parseString(json)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to save ai_providers.json: {}", e.getMessage());
        }
    }

    public static JsonObject getProvider(String name) {
        try {
            JsonObject all = JsonParser.parseString(load()).getAsJsonObject();
            if (name != null && all.has(name)) {
                return all.getAsJsonObject(name);
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to get provider '{}': {}", name, e.getMessage());
        }
        return null;
    }
}
