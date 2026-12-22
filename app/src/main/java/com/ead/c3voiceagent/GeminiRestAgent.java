package com.ead.c3voiceagent;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Fast, rock-solid REST client for Gemini generateContent API.
 * Uses structured JSON output so a single short HTTP call returns both:
 *   - colloquial Persian reply
 *   - list of ESP32-C3 hardware actions
 */
public class GeminiRestAgent {
    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");
    private final OkHttpClient httpClient;
    private final List<JSONObject> history = new ArrayList<>();

    public GeminiRestAgent() {
        httpClient = new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .build();
    }

    public JSONObject send(String apiKey, String modelName, String userText, JSONObject currentState) throws Exception {
        String model = (modelName == null || modelName.trim().isEmpty())
                ? "gemini-3.5-flash-lite" : modelName.trim();

        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + apiKey.trim();

        String stateStr = currentState != null ? currentState.toString() : "{}";
        String systemPrompt =
                "تو یک دستیار هوشمند خانگی بامزه، صمیمی و کوتاه‌گو به فارسی محاوره‌ای هستی. "
                + "سخت‌افزار خانه روی ESP32-C3: "
                + "1) چراغ RGB (WS2812 روی پایه 8): روشن/خاموش، تغییر رنگ (r,g,b از 0 تا 255)، تنظیم شدت نور (brightness از 1 تا 100) یا گام نسبی (step مثل -25 یا 25). "
                + "2) کولر (پایه 10): روشن/خاموش. "
                + "وضعیت فعلی برد: " + stateStr + ". "
                + "خروجی تو باید فقط یک JSON معتبر باشد با این ساختار دقیق: "
                + "{\"reply\":\"پاسخ کوتاه و صمیمی فارسی محاوره‌ای\",\"actions\":[{\"device\":\"light\",\"state\":\"on\",\"r\":255,\"g\":0,\"b\":0,\"brightness\":75,\"step\":-25}]}. "
                + "برای کولر: {\"device\":\"ac\",\"state\":\"on\" یا \"off\"}. "
                + "فقط فیلدهای لازم هر action را بگذار. اگر کاربر فقط گپ زد یا وضعیت پرسید، آرایه actions را خالی [] بگذار.";

        JSONArray contents = new JSONArray();
        // Include up to last 4 messages for lightweight context
        int start = Math.max(0, history.size() - 4);
        for (int i = start; i < history.size(); i++) {
            contents.put(history.get(i));
        }

        JSONObject userContent = new JSONObject()
                .put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", userText)));
        contents.put(userContent);

        JSONObject body = new JSONObject()
                .put("system_instruction", new JSONObject()
                        .put("parts", new JSONArray().put(new JSONObject().put("text", systemPrompt))))
                .put("contents", contents)
                .put("generationConfig", new JSONObject()
                        .put("temperature", 0.4)
                        .put("maxOutputTokens", 220)
                        .put("responseMimeType", "application/json"));

        Request req = new Request.Builder()
                .url(url)
                .post(RequestBody.create(body.toString(), JSON_TYPE))
                .build();

        try (Response resp = httpClient.newCall(req).execute()) {
            String respStr = resp.body() != null ? resp.body().string() : "";
            if (!resp.isSuccessful()) {
                throw new Exception("HTTP " + resp.code() + ": " + respStr);
            }
            JSONObject root = new JSONObject(respStr);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                throw new Exception("پاسخ خالی از مدل");
            }
            String text = candidates.getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim();

            // Strip markdown fences if any
            if (text.startsWith("```")) {
                int firstNl = text.indexOf('\n');
                if (firstNl > 0) text = text.substring(firstNl + 1);
                if (text.endsWith("```")) text = text.substring(0, text.length() - 3);
                text = text.trim();
            }

            JSONObject parsed = new JSONObject(text);

            // Save lightweight history
            history.add(userContent);
            history.add(new JSONObject()
                    .put("role", "model")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", text))));
            while (history.size() > 8) {
                history.remove(0);
            }

            return parsed;
        }
    }
}
