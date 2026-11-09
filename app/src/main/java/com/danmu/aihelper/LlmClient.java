package com.danmu.aihelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 极简 OpenAI 兼容客户端，只用 HttpURLConnection，不引第三方库。
 * 火山方舟 / DeepSeek / Moonshot / 中转站 只要是 /chat/completions 都能用。
 */
public class LlmClient {

    private static final int CONNECT_TIMEOUT = 12000;
    private static final int READ_TIMEOUT = 45000;

    public String reply(Config cfg, String nick, String text) throws IOException, org.json.JSONException {
        return chat(cfg, cfg.persona(),
                "观众「" + nick + "」在直播间发弹幕：" + text
                        + "\n请你作为主播，直接给出你要说出口的那一句话，"
                        + "不要加引号、不要加旁白、不要解释。",
                0.8, 160);
    }

    /**
     * 把知识库里命中的多条短片段，连成一句通顺的口播。
     * 强约束：不许新增信息/数字/承诺 —— 事实只能来自片段，模型只做"连接"这件事。
     */
    public String fuse(Config cfg, java.util.List<String> fragments) throws IOException, org.json.JSONException {
        StringBuilder sb = new StringBuilder();
        sb.append("观众一条弹幕同时问到了下面几件事，这是直播间知识库里的原话片段：\n");
        for (int i = 0; i < fragments.size(); i++) {
            sb.append(i + 1).append(". ").append(fragments.get(i)).append("\n");
        }
        sb.append("请把它们连成一句自然、口语、连贯的中文，主播可以直接念出来。\n")
                .append("硬规则：只能用上面片段里已有的信息，不许新增任何信息、数字、价格、承诺、链接；")
                .append("不许解释、不许加引号、不许出现“片段”“第几条”“以上”这类词；")
                .append("不超过 30 个字；直接输出那一句话。");
        return chat(cfg, "你是直播间主播的口播改写助手，只做连接，不做创作。", sb.toString(), 0.2, 80);
    }

    private String chat(Config cfg, String system, String userPrompt, double temperature, int maxTokens)
            throws IOException, org.json.JSONException {
        String base = cfg.baseUrl().trim();
        if (base.isEmpty()) {
            throw new IOException("API 地址为空");
        }
        if (cfg.model().trim().isEmpty()) {
            throw new IOException("模型ID为空：去方舟控制台「开通管理」点模型名，复制 Model ID 填进来");
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String url = base.endsWith("/chat/completions") ? base : base + "/chat/completions";

        JSONObject body = new JSONObject();
        String model = cfg.model().trim();
        body.put("model", model);
        // 豆包 2.x 默认开启深度思考，会先生成一长段思维链，直播场景等不起，这里明确关掉
        if (model.toLowerCase().startsWith("doubao")) {
            body.put("thinking", new JSONObject().put("type", "disabled"));
        }

        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", system));
        messages.put(new JSONObject().put("role", "user").put("content", userPrompt));
        body.put("messages", messages);
        body.put("temperature", temperature);
        body.put("max_tokens", maxTokens);
        body.put("stream", false);

        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT);
            conn.setReadTimeout(READ_TIMEOUT);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey());
            conn.setRequestProperty("Accept", "application/json");
            conn.setFixedLengthStreamingMode(payload.length);

            OutputStream os = conn.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();

            int code = conn.getResponseCode();
            InputStream is = (code >= 400) ? conn.getErrorStream() : conn.getInputStream();
            String resp = readAll(is);
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + "：" + shorten(resp, 200));
            }
            JSONObject obj = new JSONObject(resp);
            return extractContent(obj);
        } catch (java.net.SocketTimeoutException e) {
            throw new IOException("响应超时：等了 " + (READ_TIMEOUT / 1000)
                    + " 秒模型还没回完。多半是深度思考没关掉，或手机网络太慢");
        } catch (java.net.ConnectException e) {
            throw new IOException("连不上服务器：检查手机能不能正常上网、有没有开代理");
        } catch (java.net.UnknownHostException e) {
            throw new IOException("域名解析失败：检查网络，或 API 地址有没有写错");
        } finally {
            conn.disconnect();
        }
    }

    /** 兼容两种返回：chat/completions 的 choices，以及个别网关的 output_text */
    private String extractContent(JSONObject obj) throws org.json.JSONException {
        JSONArray choices = obj.optJSONArray("choices");
        if (choices != null && choices.length() > 0) {
            JSONObject c0 = choices.getJSONObject(0);
            JSONObject msg = c0.optJSONObject("message");
            if (msg != null) {
                String content = msg.optString("content", "");
                if (content != null && !content.trim().isEmpty()) {
                    return content;
                }
                // 注意：不要回退到 reasoning_content。那是思维链，念出来会变成
                // “让我想想，这位观众问的是……”这种旁白，直播里绝对不能播。
                throw new org.json.JSONException("模型只返回了思维链，没有正文。"
                        + "深度思考没关掉，或该模型不支持 thinking 字段");
            }
            String text = c0.optString("text", "");
            if (text != null && !text.trim().isEmpty()) {
                return text;
            }
        }
        String outputText = obj.optString("output_text", "");
        if (outputText != null && !outputText.trim().isEmpty()) {
            return outputText;
        }
        throw new org.json.JSONException("返回体里没找到文本：" + shorten(obj.toString(), 200));
    }

    public String testConnection(Config cfg) throws IOException, org.json.JSONException {
        return reply(cfg, "测试观众", "主播你好，第一次来，随便说句话吧");
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) {
            return "";
        }
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) {
            sb.append(line);
        }
        br.close();
        return sb.toString();
    }

    static String shorten(String s, int max) {
        if (s == null) {
            return "";
        }
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
