package com.xingyuebot.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.AiProvidersStore;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class AiManager {
    private final HttpClient httpClient;
    private final ExecutorService executor;
    private final java.util.Map<String, java.util.List<JsonObject>> conversationHistory = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_HISTORY = 10;

    public AiManager() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.executor = Executors.newSingleThreadExecutor();
        XingyueBot.LOGGER.info("AiManager initialized");
    }

    private void loadProviderConfig() {
        String provider = Config.aiProvider;
        if (provider == null || provider.isEmpty() || "custom".equals(provider)) return;

        JsonObject data = AiProvidersStore.getProvider(provider);
        if (data == null) return;

        if (data.has("endpoint")) Config.aiEndpoint = data.get("endpoint").getAsString();
        if (data.has("model")) Config.aiModel = data.get("model").getAsString();
        if (data.has("apiKey")) Config.aiApiKey = data.get("apiKey").getAsString();
        if (data.has("systemPrompt")) Config.aiSystemPrompt = data.get("systemPrompt").getAsString();
        if (data.has("temperature")) Config.aiTemperature = data.get("temperature").getAsDouble();
        if (data.has("maxTokens")) Config.aiMaxTokens = data.get("maxTokens").getAsInt();
    }

    public void chatAsync(String userMessage, String convId, Consumer<String> onResponse, Consumer<String> onError) {
        executor.execute(() -> {
            try {
                loadProviderConfig();
                String response = chat(userMessage, convId);
                if (response != null) {
                    onResponse.accept(response);
                } else {
                    onError.accept("AI 返回了空响应");
                }
            } catch (Exception e) {
                XingyueBot.LOGGER.error("AI chat error: {}", e.getMessage());
                onError.accept("AI 请求失败: " + e.getMessage());
            }
        });
    }

    private String chat(String userMessage, String convId) throws Exception {
        String endpoint = Config.aiEndpoint;
        if (endpoint == null || endpoint.isEmpty()) {
            return "AI 接口地址未配置";
        }

        JsonObject body = new JsonObject();
        body.addProperty("model", Config.aiModel);

        JsonArray messages = new JsonArray();

        String context = "";
        java.time.ZonedDateTime nowTime = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        String fullTimeStr = nowTime.format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE HH:mm", java.util.Locale.CHINESE));
        context = "\n当前北京时间: " + fullTimeStr;
        if (Config.aiWebSearch) {
            String special = searchSpecial(userMessage);
            if (special != null) {
                context += "\n\n" + special;
            } else {
                XingyueBot.LOGGER.info("Web search enabled, searching '{}' via {}", userMessage, Config.aiSearchMode);
                String searchResults = searchWeb(userMessage);
                if (!searchResults.isEmpty()) {
                    XingyueBot.LOGGER.info("Web search returned {} chars of results", searchResults.length());
                    context += "\n\n以下是从互联网搜索到的相关信息：\n" + searchResults + "\n\n请结合以上信息回答用户的问题。如果搜索内容与问题无关，请忽略搜索内容。";
                } else {
                    XingyueBot.LOGGER.warn("Web search returned empty results for '{}' (mode: {})", userMessage, Config.aiSearchMode);
                }
            }
        }

        JsonObject systemMsg = new JsonObject();
        systemMsg.addProperty("role", "system");
        systemMsg.addProperty("content", Config.aiSystemPrompt + context);
        messages.add(systemMsg);

        if (convId != null) {
            java.util.List<JsonObject> history = conversationHistory.get(convId);
            if (history != null) {
                for (JsonObject msg : history) {
                    messages.add(msg);
                }
            }
        }

        JsonObject userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        userMsg.addProperty("content", userMessage);
        messages.add(userMsg);

        body.add("messages", messages);
        body.addProperty("temperature", Config.aiTemperature);
        body.addProperty("max_tokens", Config.aiMaxTokens);

        if (Config.aiWebSearch && "deepseek".equals(Config.aiProvider)) {
            body.addProperty("enable_search", true);
        }

        String url = endpoint.endsWith("/chat/completions") ? endpoint : endpoint.replaceAll("/+$", "") + "/chat/completions";
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + Config.aiApiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .timeout(Duration.ofSeconds(60))
                .build();

        HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (resp.statusCode() != 200) {
            XingyueBot.LOGGER.warn("AI API returned {}: {}", resp.statusCode(), resp.body());
            return "AI 请求失败 (HTTP " + resp.statusCode() + ")";
        }

        JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();

        if (json.has("error")) {
            String err = json.get("error").getAsJsonObject().get("message").getAsString();
            return "AI 返回错误: " + err;
        }

        JsonArray choices = json.getAsJsonArray("choices");
        if (choices == null || choices.size() == 0) {
            return "AI 返回了空结果";
        }

        String content = choices.get(0).getAsJsonObject()
                .getAsJsonObject("message")
                .get("content")
                .getAsString();

        if (content != null && convId != null) {
            content = content.trim();
            java.util.List<JsonObject> history = conversationHistory.computeIfAbsent(convId, k -> new java.util.ArrayList<>());
            JsonObject userEntry = new JsonObject();
            userEntry.addProperty("role", "user");
            userEntry.addProperty("content", userMessage);
            history.add(userEntry);
            JsonObject asstEntry = new JsonObject();
            asstEntry.addProperty("role", "assistant");
            asstEntry.addProperty("content", content);
            history.add(asstEntry);
            while (history.size() > MAX_HISTORY * 2) {
                history.remove(0);
            }
        }

        return content != null ? content.trim() : null;
    }

    private static final java.util.Map<String, String> CITY_WEATHER_CODES = new java.util.HashMap<>();
    private static final java.util.Map<String, String> CITY_BENDIBAO_PREFIX = new java.util.HashMap<>();
    private static final java.util.Map<String, String> DISTRICT_WEATHER_CODES = new java.util.HashMap<>();
    static {
        CITY_WEATHER_CODES.put("北京", "101010100"); CITY_BENDIBAO_PREFIX.put("北京", "bj");
        CITY_WEATHER_CODES.put("上海", "101020100"); CITY_BENDIBAO_PREFIX.put("上海", "sh");
        CITY_WEATHER_CODES.put("广州", "101280101"); CITY_BENDIBAO_PREFIX.put("广州", "gz");
        CITY_WEATHER_CODES.put("深圳", "101280601"); CITY_BENDIBAO_PREFIX.put("深圳", "sz");
        CITY_WEATHER_CODES.put("杭州", "101210101"); CITY_BENDIBAO_PREFIX.put("杭州", "hz");
        CITY_WEATHER_CODES.put("南京", "101190101"); CITY_BENDIBAO_PREFIX.put("南京", "nj");
        CITY_WEATHER_CODES.put("成都", "101270101"); CITY_BENDIBAO_PREFIX.put("成都", "cd");
        CITY_WEATHER_CODES.put("重庆", "101040100"); CITY_BENDIBAO_PREFIX.put("重庆", "cq");
        CITY_WEATHER_CODES.put("武汉", "101200101"); CITY_BENDIBAO_PREFIX.put("武汉", "wh");
        CITY_WEATHER_CODES.put("西安", "101110101"); CITY_BENDIBAO_PREFIX.put("西安", "xa");
        CITY_WEATHER_CODES.put("天津", "101030100"); CITY_BENDIBAO_PREFIX.put("天津", "tj");
        CITY_WEATHER_CODES.put("苏州", "101190401");
        CITY_WEATHER_CODES.put("长沙", "101250101"); CITY_BENDIBAO_PREFIX.put("长沙", "cs");
        CITY_WEATHER_CODES.put("郑州", "101180101");
        CITY_WEATHER_CODES.put("东莞", "101281601"); CITY_BENDIBAO_PREFIX.put("东莞", "dg");
        CITY_WEATHER_CODES.put("青岛", "101120201");
        CITY_WEATHER_CODES.put("沈阳", "101070101");
        CITY_WEATHER_CODES.put("宁波", "101210401");
        CITY_WEATHER_CODES.put("昆明", "101290101");
        CITY_WEATHER_CODES.put("大连", "101070201");
        CITY_WEATHER_CODES.put("厦门", "101230201");
        CITY_WEATHER_CODES.put("福州", "101230101");
        CITY_WEATHER_CODES.put("哈尔滨", "101050101");
        CITY_WEATHER_CODES.put("济南", "101120101");
        CITY_WEATHER_CODES.put("南宁", "101300101");
        CITY_WEATHER_CODES.put("长春", "101060101");
        CITY_WEATHER_CODES.put("石家庄", "101090101");
        CITY_WEATHER_CODES.put("南昌", "101240101");
        CITY_WEATHER_CODES.put("贵阳", "101260101");
        CITY_WEATHER_CODES.put("太原", "101100101");
        CITY_WEATHER_CODES.put("珠海", "101280701"); CITY_BENDIBAO_PREFIX.put("珠海", "zh");
        CITY_WEATHER_CODES.put("惠州", "101280301");
        CITY_WEATHER_CODES.put("海口", "101310101");
        CITY_WEATHER_CODES.put("乌鲁木齐", "101130101");
        CITY_WEATHER_CODES.put("兰州", "101160101");
        CITY_WEATHER_CODES.put("中山", "101281701");
        CITY_WEATHER_CODES.put("佛山", "101280301"); CITY_BENDIBAO_PREFIX.put("佛山", "fs");

        DISTRICT_WEATHER_CODES.put("海淀", "101010200");
        DISTRICT_WEATHER_CODES.put("朝阳", "101010300");
        DISTRICT_WEATHER_CODES.put("顺义", "101010400");
        DISTRICT_WEATHER_CODES.put("怀柔", "101010500");
        DISTRICT_WEATHER_CODES.put("通州", "101010600");
        DISTRICT_WEATHER_CODES.put("昌平", "101010700");
        DISTRICT_WEATHER_CODES.put("延庆", "101010800");
        DISTRICT_WEATHER_CODES.put("丰台", "101010900");
        DISTRICT_WEATHER_CODES.put("石景山", "101011000");
        DISTRICT_WEATHER_CODES.put("大兴", "101011100");
        DISTRICT_WEATHER_CODES.put("房山", "101011200");
        DISTRICT_WEATHER_CODES.put("密云", "101011300");
        DISTRICT_WEATHER_CODES.put("门头沟", "101011400");
        DISTRICT_WEATHER_CODES.put("平谷", "101011500");
        DISTRICT_WEATHER_CODES.put("闵行", "101020200");
        DISTRICT_WEATHER_CODES.put("宝山", "101020300");
        DISTRICT_WEATHER_CODES.put("嘉定", "101020500");
        DISTRICT_WEATHER_CODES.put("浦东", "101020600");
        DISTRICT_WEATHER_CODES.put("金山", "101020700");
        DISTRICT_WEATHER_CODES.put("松江", "101020900");
        DISTRICT_WEATHER_CODES.put("奉贤", "101021000");
        DISTRICT_WEATHER_CODES.put("崇明", "101021100");
        DISTRICT_WEATHER_CODES.put("徐汇", "101021200");
        DISTRICT_WEATHER_CODES.put("天河", "101280102");
        DISTRICT_WEATHER_CODES.put("黄埔", "101280105");
        DISTRICT_WEATHER_CODES.put("南山", "101280602");
        DISTRICT_WEATHER_CODES.put("福田", "101280603");
        DISTRICT_WEATHER_CODES.put("罗湖", "101280604");
        DISTRICT_WEATHER_CODES.put("西湖", "101210102");
        DISTRICT_WEATHER_CODES.put("余杭", "101210106");
        DISTRICT_WEATHER_CODES.put("江宁", "101190103");
        DISTRICT_WEATHER_CODES.put("武侯", "101270102");
        DISTRICT_WEATHER_CODES.put("锦江", "101270104");
        DISTRICT_WEATHER_CODES.put("渝中", "101040101");
        DISTRICT_WEATHER_CODES.put("武昌", "101200102");
        DISTRICT_WEATHER_CODES.put("雁塔", "101110102");
        DISTRICT_WEATHER_CODES.put("河西", "101030102");
        DISTRICT_WEATHER_CODES.put("滨海", "101030301");
        DISTRICT_WEATHER_CODES.put("岳麓", "101250102");
        DISTRICT_WEATHER_CODES.put("金水", "101180101");
        DISTRICT_WEATHER_CODES.put("虎门", "101281602");
        DISTRICT_WEATHER_CODES.put("长安", "101281604");
        DISTRICT_WEATHER_CODES.put("崂山", "101120203");
        DISTRICT_WEATHER_CODES.put("市南", "101120202");
        DISTRICT_WEATHER_CODES.put("鼓楼", "101190102");
        DISTRICT_WEATHER_CODES.put("思明", "101230202");
        DISTRICT_WEATHER_CODES.put("历下", "101120102");
        DISTRICT_WEATHER_CODES.put("香洲", "101280702");
        DISTRICT_WEATHER_CODES.put("禅城", "101280302");
        DISTRICT_WEATHER_CODES.put("南海", "101280303");
        DISTRICT_WEATHER_CODES.put("顺德", "101280304");
    }

    private static final java.util.Set<String> MC_KEYWORDS = java.util.Set.of(
            "我的世界", "minecraft", "Minecraft", "MC", "mc", "模组", "mod", "Mod", "MOD",
            "指令", "合成", "附魔", "Forge", "forge", "Fabric", "fabric",
            "NeoForge", "neoforge", "红石", "下界", "末地", "地狱", "凋零",
            "苦力怕", "僵尸", "骷髅", "末影", "村民", "铁傀儡", "附魔台",
            "工作台", "熔炉", "箱子", "酿造", "信标", "酿造台");

    private String searchSpecial(String query) {
        boolean isMcQuery = false;
        for (String kw : MC_KEYWORDS) {
            if (query.contains(kw)) { isMcQuery = true; break; }
        }
        if (isMcQuery) {
            String mcResult = searchMcmod(query);
            if (mcResult != null) return mcResult;
            return null;
        }
        String city = extractCity(query);
        if (city != null) {
            if (query.contains("天气") || query.contains("温度") || query.contains("下雨") || query.contains("晴")
                    || query.contains("雨") || query.contains("雪") || query.contains("台风") || query.contains("气温")) {
                return fetchWeather(city);
            }
            if (query.contains("限行") || query.contains("尾号")) {
                String xianxing = fetchXianxing(city);
                if (xianxing != null) return xianxing;
            }
        }
        return null;
    }

    private String extractCity(String query) {
        for (String district : DISTRICT_WEATHER_CODES.keySet()) {
            if (query.contains(district + "区") || query.contains(district + "县")) {
                String code = DISTRICT_WEATHER_CODES.get(district);
                for (var entry : CITY_WEATHER_CODES.entrySet()) {
                    if (code.startsWith(entry.getValue().substring(0, 5))) {
                        return district + "区(" + entry.getKey() + ")";
                    }
                }
                return district + "区";
            }
        }
        for (String city : CITY_WEATHER_CODES.keySet()) {
            if (query.contains(city)) return city;
        }
        return null;
    }

    private String fetchWeather(String city) {
        String code = CITY_WEATHER_CODES.get(city);
        boolean isDistrict = code == null;
        if (isDistrict) {
            int idx = city.indexOf("(");
            String districtName = idx > 0 ? city.substring(0, idx) : city;
            code = DISTRICT_WEATHER_CODES.get(districtName.replace("区", "").replace("县", ""));
            if (code == null) return null;
        }
        String displayName = city.replaceAll("\\(.*?\\)", "");
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://www.weather.com.cn/weather1d/" + code + ".shtml"))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                String html = resp.body();
                StringBuilder sb = new StringBuilder();
                sb.append("【").append(city).append("天气】\n");
                java.util.regex.Matcher tm = java.util.regex.Pattern.compile(
                        "<p class=\"tem\">(.*?)</p>", java.util.regex.Pattern.DOTALL).matcher(html);
                if (tm.find()) {
                    sb.append("温度: ").append(tm.group(1).replaceAll("<[^>]+>", "").trim()).append("\n");
                }
                java.util.regex.Matcher wm = java.util.regex.Pattern.compile(
                        "<p class=\"wea\">(.*?)</p>", java.util.regex.Pattern.DOTALL).matcher(html);
                if (wm.find()) {
                    sb.append("天气: ").append(wm.group(1).replaceAll("<[^>]+>", "").trim()).append("\n");
                }
                java.util.regex.Matcher wim = java.util.regex.Pattern.compile(
                        "<p class=\"win\">(.*?)</p>", java.util.regex.Pattern.DOTALL).matcher(html);
                if (wim.find()) {
                    sb.append("风力: ").append(wim.group(1).replaceAll("<[^>]+>", "").trim()).append("\n");
                }
                java.util.regex.Matcher hum = java.util.regex.Pattern.compile(
                        "<span class=\"humi\">(.*?)</span>", java.util.regex.Pattern.DOTALL).matcher(html);
                if (hum.find()) {
                    sb.append("湿度: ").append(hum.group(1).replaceAll("<[^>]+>", "").trim()).append("\n");
                }
                String result = sb.toString().trim();
                if (result.length() > 10) {
                    XingyueBot.LOGGER.info("Fetched weather for {} ({} chars)", city, result.length());
                    return result;
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Weather fetch error for {}: {}", city, e.getMessage());
        }
        return null;
    }

    private String fetchXianxing(String city) {
        String prefix = CITY_BENDIBAO_PREFIX.get(city);
        if (prefix == null) return null;
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://m." + prefix + ".bendibao.com/news/xianxingchaxun/"))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                String html = resp.body();
                StringBuilder sb = new StringBuilder();
                sb.append("【").append(city).append("限行尾号查询】\n");
                // new page format (since ~2025 redesign): .today .date + .today .rule
                java.util.regex.Matcher ndm = java.util.regex.Pattern.compile(
                        "<div\\s+class=\"today\">.*?<div\\s+class=\"date[^\"]*\">(.*?)</div>.*?<div\\s+class=\"rule[^\"]*\">(.*?)</div>",
                        java.util.regex.Pattern.DOTALL).matcher(html);
                boolean newFormat = ndm.find();
                if (newFormat) {
                    sb.append("今日(").append(ndm.group(1).trim()).append("): ").append(ndm.group(2).trim()).append("\n");
                    java.util.regex.Matcher ntm = java.util.regex.Pattern.compile(
                            "<div\\s+class=\"tomorrow\">.*?<div\\s+class=\"date[^\"]*\">(.*?)</div>.*?<div\\s+class=\"rule[^\"]*\">(.*?)</div>",
                            java.util.regex.Pattern.DOTALL).matcher(html);
                    if (ntm.find()) {
                        sb.append("明日(").append(ntm.group(1).trim()).append("): ").append(ntm.group(2).trim()).append("\n");
                    }
                }
                // old page format fallback
                if (!newFormat) {
                    java.util.regex.Matcher dm = java.util.regex.Pattern.compile(
                            "<div[^>]*class=\"[^\"]*limit-num[^\"]*\"[^>]*>(.*?)</div>",
                            java.util.regex.Pattern.DOTALL).matcher(html);
                    if (dm.find()) {
                        sb.append("今日限行: ").append(dm.group(1).replaceAll("<[^>]+>", "").trim()).append("\n");
                    }
                    java.util.regex.Matcher nm = java.util.regex.Pattern.compile(
                            "<div[^>]*class=\"[^\"]*limit-date[^\"]*\"[^>]*>(.*?)</div>",
                            java.util.regex.Pattern.DOTALL).matcher(html);
                    if (nm.find()) {
                        sb.append("日期: ").append(nm.group(1).replaceAll("<[^>]+>", "").trim()).append("\n");
                    }
                    java.util.regex.Matcher rm = java.util.regex.Pattern.compile(
                            "<div[^>]*class=\"[^\"]*limit-rule[^\"]*\"[^>]*>(.*?)</div>",
                            java.util.regex.Pattern.DOTALL).matcher(html);
                    if (rm.find()) {
                        sb.append("规则: ").append(rm.group(1).replaceAll("<[^>]+>", "").trim()).append("\n");
                    }
                }
                String result = sb.toString().trim();
                if (result.length() > 10) {
                    XingyueBot.LOGGER.info("Fetched xianxing for {} ({} chars)", city, result.length());
                    return result;
                }
                XingyueBot.LOGGER.warn("Xianxing page for {} parsed but no limit info found (page len: {})", city, html.length());
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Xianxing fetch error for {}: {}", city, e.getMessage());
        }
        return null;
    }

    private String searchMcmod(String query) {
        try {
            String searchKey = java.net.URLEncoder.encode(query.replaceAll("我的世界|minecraft|MC|mc|模组|mod|Mod|MOD|指令|教程", "").trim(), "UTF-8");
            if (searchKey.isEmpty()) return null;
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://searchmc.iua.cc/search?key=" + searchKey + "&page=1"))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                StringBuilder sb = new StringBuilder();
                sb.append("【MC百科搜索结果】\n");
                JsonArray data = json.has("data") ? json.getAsJsonArray("data") : null;
                if (data != null) {
                    int count = 0;
                    for (int i = 0; i < data.size() && count < 5; i++) {
                        JsonObject item = data.get(i).getAsJsonObject();
                        String title = item.has("title") ? item.get("title").getAsString() : "";
                        String desc = item.has("description") ? item.get("description").getAsString() : "";
                        String link = item.has("url") ? item.get("url").getAsString() : "";
                        if (!title.isEmpty()) {
                            sb.append(count + 1).append(". ").append(title).append("\n");
                            if (!desc.isEmpty()) sb.append("   ").append(desc.replaceAll("<[^>]+>", "").trim()).append("\n");
                            if (!link.isEmpty()) sb.append("   链接: ").append(link).append("\n");
                            sb.append("\n");
                            count++;
                        }
                    }
                    if (count > 0) {
                        XingyueBot.LOGGER.info("MC百科 search returned {} results for '{}'", count, query);
                        return sb.toString().trim();
                    }
                }
                XingyueBot.LOGGER.warn("MC百科 search returned no results for '{}'", query);
            } else {
                XingyueBot.LOGGER.warn("MC百科 search API returned HTTP {}", resp.statusCode());
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("MC百科 search error: {}", e.getMessage());
        }
        try {
            String fallbackKey = java.net.URLEncoder.encode(query, "UTF-8");
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://www.mcmod.cn/search.html?key=" + fallbackKey))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                String html = resp.body();
                StringBuilder sb = new StringBuilder();
                sb.append("【MC百科搜索结果】\n");
                java.util.regex.Pattern rp = java.util.regex.Pattern.compile(
                        "<div[^>]*class=\"[^\"]*result-item[^\"]*\"[^>]*>(.*?)</div>\\s*</div>",
                        java.util.regex.Pattern.DOTALL);
                java.util.regex.Matcher rm = rp.matcher(html);
                int count = 0;
                while (rm.find() && count < 5) {
                    String block = rm.group(1);
                    String title = "";
                    String link = "";
                    java.util.regex.Matcher lm = java.util.regex.Pattern.compile(
                            "<a[^>]*href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>",
                            java.util.regex.Pattern.DOTALL).matcher(block);
                    if (lm.find()) {
                        link = lm.group(1);
                        title = lm.group(2).replaceAll("<[^>]+>", "").trim();
                    }
                    if (!title.isEmpty()) {
                        sb.append(count + 1).append(". ").append(title).append("\n");
                        if (!link.isEmpty()) sb.append("   链接: ").append(link).append("\n");
                        sb.append("\n");
                        count++;
                    }
                }
                if (count > 0) {
                    XingyueBot.LOGGER.info("MC百科 fallback search returned {} results", count);
                    return sb.toString().trim();
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("MC百科 fallback error: {}", e.getMessage());
        }
        return null;
    }

    private String searchWeb(String query) {
        String dateQuery = query + " " + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日"));
        String result = switch (Config.aiSearchMode) {
            case "custom" -> searchCustom(dateQuery);
            case "baidu" -> searchBaidu(dateQuery);
            default -> searchBing(dateQuery);
        };
        if (result.isEmpty()) {
            result = "baidu".equals(Config.aiSearchMode) ? searchBing(dateQuery) : searchBaidu(dateQuery);
        }
        return result;
    }

    private String searchBing(String query) {
        try {
            String url = "https://cn.bing.com/search?q=" + java.net.URLEncoder.encode(query, "UTF-8") + "&count=5";
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                String html = resp.body();
                StringBuilder sb = new StringBuilder();
                String[] blocks = html.split("<li[^>]*class=\"[^\"]*b_algo[^\"]*\"");
                int count = 0;
                for (int i = 1; i < blocks.length && count < 5; i++) {
                    String block = blocks[i].split("</li>")[0];
                    String title = "";
                    String link = "";
                    java.util.regex.Matcher tm = java.util.regex.Pattern.compile(
                            "<a[^>]*href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>",
                            java.util.regex.Pattern.DOTALL).matcher(block);
                    if (tm.find()) {
                        link = tm.group(1);
                        title = tm.group(2).replaceAll("<[^>]+>", "").trim();
                    }
                    if (title.isEmpty()) {
                        java.util.regex.Matcher tm2 = java.util.regex.Pattern.compile(
                                "<h2>(.*?)</h2>", java.util.regex.Pattern.DOTALL).matcher(block);
                        if (tm2.find()) {
                            java.util.regex.Matcher am = java.util.regex.Pattern.compile(
                                    "<a[^>]*href=\"(https?://[^\"]+)\"[^>]*>", java.util.regex.Pattern.DOTALL).matcher(tm2.group(1));
                            if (am.find()) link = am.group(1);
                            title = tm2.group(1).replaceAll("<[^>]+>", "").trim();
                        }
                    }
                    String snippet = "";
                    java.util.regex.Matcher sm = java.util.regex.Pattern.compile(
                            "<p[^>]*>(.*?)</p>|<div[^>]*class=\"[^\"]*b_lineclamp[^\"]*\"[^>]*>(.*?)</div>",
                            java.util.regex.Pattern.DOTALL).matcher(block);
                    if (sm.find()) {
                        snippet = (sm.group(1) != null ? sm.group(1) : sm.group(2)).replaceAll("<[^>]+>", "").trim();
                    }
                    if (!title.isEmpty()) {
                        sb.append(count + 1).append(". ").append(title).append("\n");
                        if (!snippet.isEmpty()) sb.append("   ").append(snippet).append("\n");
                        if (!link.isEmpty()) sb.append("   来源: ").append(link).append("\n");
                        sb.append("\n");
                        count++;
                    }
                }
                if (count > 0) {
                    XingyueBot.LOGGER.info("Bing search parsed {} results", count);
                    return sb.toString().trim();
                }
                String debug = html.length() > 800 ? html.substring(0, 800) : html;
                XingyueBot.LOGGER.warn("Bing search returned HTML but no results matched (first 800 chars): {}", debug);
            } else {
                XingyueBot.LOGGER.warn("Bing search returned HTTP {}", resp.statusCode());
            }
        } catch (java.net.http.HttpTimeoutException e) {
            XingyueBot.LOGGER.warn("Bing search timed out (connect to cn.bing.com failed)");
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Bing search error: {}", e.getMessage());
        }
        return "";
    }

    private String searchWikipedia(String query) {
        try {
            String url = "https://zh.wikipedia.org/w/api.php?action=query&list=search&srsearch="
                    + java.net.URLEncoder.encode(query, "UTF-8")
                    + "&format=json&utf8=1&srlimit=5&srprop=snippet";
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "XingyueBot/1.0")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                JsonObject queryResult = json.has("query") ? json.getAsJsonObject("query") : null;
                if (queryResult != null) {
                    JsonArray search = queryResult.has("search") ? queryResult.getAsJsonArray("search") : null;
                    if (search != null && search.size() > 0) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < Math.min(5, search.size()); i++) {
                            JsonObject item = search.get(i).getAsJsonObject();
                            String title = item.has("title") ? item.get("title").getAsString() : "";
                            String snippet = item.has("snippet") ? item.get("snippet").getAsString()
                                    .replaceAll("<[^>]+>", "") : "";
                            sb.append(i + 1).append(". ").append(title).append("\n");
                            if (!snippet.isEmpty()) sb.append("   ").append(snippet).append("\n");
                            sb.append("   来源: https://zh.wikipedia.org/wiki/")
                                    .append(title.replace(" ", "_"))
                                    .append("\n\n");
                        }
                        return sb.toString().trim();
                    }
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Wikipedia search error: {}", e.getMessage());
        }
        return "";
    }

    private String searchBaidu(String query) {
        try {
            String url = "https://www.baidu.com/s?wd=" + java.net.URLEncoder.encode(query, "UTF-8") + "&rn=5";
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Accept", "text/html")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                String html = resp.body();
                StringBuilder sb = new StringBuilder();
                String[] blocks = html.split("<div[^>]*class=\"[^\"]*result[^\"]*\"[^>]*>");
                int count = 0;
                for (int i = 1; i < blocks.length && count < 5; i++) {
                    String seg = blocks[i];
                    String title = "";
                    String link = "";
                    java.util.regex.Matcher lm = java.util.regex.Pattern.compile(
                            "<a[^>]*href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>",
                            java.util.regex.Pattern.DOTALL).matcher(seg);
                    if (lm.find()) {
                        link = lm.group(1);
                        title = lm.group(2).replaceAll("<[^>]+>", "").trim();
                    }
                    if (title.isEmpty()) {
                        java.util.regex.Matcher lm2 = java.util.regex.Pattern.compile(
                                "<h3[^>]*>.*?<a[^>]*href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>",
                                java.util.regex.Pattern.DOTALL).matcher(seg);
                        if (lm2.find()) {
                            link = lm2.group(1);
                            title = lm2.group(2).replaceAll("<[^>]+>", "").trim();
                        }
                    }
                    String snippet = "";
                    java.util.regex.Matcher sm = java.util.regex.Pattern.compile(
                            "<span[^>]*class=\"[^\"]*content-right[^\"]*\"[^>]*>(.*?)</span>",
                            java.util.regex.Pattern.DOTALL).matcher(seg);
                    if (sm.find()) {
                        snippet = sm.group(1).replaceAll("<[^>]+>", "").trim();
                    }
                    if (snippet.isEmpty()) {
                        java.util.regex.Matcher am = java.util.regex.Pattern.compile(
                                "class=\"[^\"]*c-abstract[^\"]*\"[^>]*>(.*?)<",
                                java.util.regex.Pattern.DOTALL).matcher(seg);
                        if (am.find()) {
                            snippet = am.group(1).replaceAll("<[^>]+>", "").trim();
                        }
                    }
                    if (snippet.isEmpty()) {
                        java.util.regex.Matcher pm = java.util.regex.Pattern.compile(
                                "<span[^>]*class=\"[^\"]*abstract[^\"]*\"[^>]*>(.*?)</span>",
                                java.util.regex.Pattern.DOTALL).matcher(seg);
                        if (pm.find()) {
                            snippet = pm.group(1).replaceAll("<[^>]+>", "").trim();
                        }
                    }
                    if (!title.isEmpty()) {
                        sb.append(count + 1).append(". ").append(title).append("\n");
                        if (!snippet.isEmpty()) sb.append("   ").append(snippet).append("\n");
                        if (!link.isEmpty() && !link.contains("baidu.com")) sb.append("   来源: ").append(link).append("\n");
                        sb.append("\n");
                        count++;
                    }
                }
                if (count > 0) {
                    XingyueBot.LOGGER.info("Baidu search parsed {} results", count);
                    return sb.toString().trim();
                }
                String debug = html.length() > 800 ? html.substring(0, 800) : html;
                XingyueBot.LOGGER.warn("Baidu search returned HTML but no results matched (first 800 chars): {}", debug);
            } else {
                XingyueBot.LOGGER.warn("Baidu search returned HTTP {}", resp.statusCode());
            }
        } catch (java.net.http.HttpTimeoutException e) {
            XingyueBot.LOGGER.warn("Baidu search timed out (connect to baidu.com failed)");
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Baidu search error: {}", e.getMessage());
        }
        return "";
    }

    private String searchCustom(String query) {
        try {
            StringBuilder urlBuilder = new StringBuilder(Config.aiSearchEngine);
            urlBuilder.append(urlBuilder.indexOf("?") > 0 ? "&" : "?");
            if (Config.aiSearchApiKey != null && !Config.aiSearchApiKey.isEmpty()) {
                urlBuilder.append("key=").append(java.net.URLEncoder.encode(Config.aiSearchApiKey, "UTF-8")).append("&");
            }
            urlBuilder.append("q=").append(java.net.URLEncoder.encode(query, "UTF-8"));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(urlBuilder.toString()))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                JsonArray items = json.has("items") ? json.getAsJsonArray("items") : null;
                if (items == null) items = json.has("results") ? json.getAsJsonArray("results") : null;
                if (items != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < Math.min(5, items.size()); i++) {
                        JsonObject item = items.get(i).getAsJsonObject();
                        String title = item.has("title") ? item.get("title").getAsString() : "";
                        String snippet = item.has("snippet") ? item.get("snippet").getAsString() : "";
                        String link = item.has("link") ? item.get("link").getAsString() : "";
                        sb.append(i + 1).append(". ").append(title).append("\n");
                        sb.append("   ").append(snippet).append("\n");
                        if (!link.isEmpty()) sb.append("   来源: ").append(link).append("\n");
                        sb.append("\n");
                    }
                    return sb.toString().trim();
                }
            } else {
                XingyueBot.LOGGER.warn("Custom search API returned {}: {}", resp.statusCode(), resp.body());
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Custom search error: {}", e.getMessage());
        }
        return "";
    }

    public String chatSync(String userMessage, String convId) {
        try {
            loadProviderConfig();
            String resp = chat(userMessage, convId);
            return resp != null ? resp : "AI 返回了空响应";
        } catch (Exception e) {
            XingyueBot.LOGGER.error("AI chat error: {}", e.getMessage());
            return "AI 请求失败: " + e.getMessage();
        }
    }

    public void shutdown() {
        executor.shutdown();
    }
}
