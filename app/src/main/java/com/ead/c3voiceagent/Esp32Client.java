package com.ead.c3voiceagent;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;
import java.util.concurrent.TimeUnit;

public class Esp32Client {
    private final OkHttpClient httpClient;

    public Esp32Client() {
        httpClient = new OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .writeTimeout(4, TimeUnit.SECONDS)
                .build();
    }

    private String normalizeBaseUrl(String ipOrUrl) {
        String s = ipOrUrl == null ? "" : ipOrUrl.trim();
        if (s.isEmpty()) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private JSONObject getJson(String url) throws Exception {
        Request req = new Request.Builder().url(url).get().build();
        try (Response resp = httpClient.newCall(req).execute()) {
            String body = resp.body() != null ? resp.body().string() : "{}";
            if (!resp.isSuccessful()) {
                throw new Exception("HTTP " + resp.code() + ": " + body);
            }
            return new JSONObject(body);
        }
    }

    public JSONObject getStatus(String ipOrUrl) throws Exception {
        String base = normalizeBaseUrl(ipOrUrl);
        if (base.isEmpty()) throw new Exception("ESP32 IP is not configured");
        return getJson(base + "/status");
    }

    public JSONObject controlLight(
            String ipOrUrl,
            String state,
            Integer r,
            Integer g,
            Integer b,
            Integer brightness,
            Integer step
    ) throws Exception {
        String base = normalizeBaseUrl(ipOrUrl);
        if (base.isEmpty()) throw new Exception("ESP32 IP is not configured");

        StringBuilder sb = new StringBuilder(base).append("/light?");
        boolean first = true;
        if (state != null && !state.isEmpty()) {
            sb.append(first ? "" : "&").append("state=").append(state);
            first = false;
        }
        if (r != null && g != null && b != null) {
            sb.append(first ? "" : "&").append("r=").append(r)
              .append("&g=").append(g)
              .append("&b=").append(b);
            first = false;
        }
        if (brightness != null) {
            sb.append(first ? "" : "&").append("brightness=").append(brightness);
            first = false;
        }
        if (step != null) {
            sb.append(first ? "" : "&").append("step=").append(step);
        }
        return getJson(sb.toString());
    }

    public JSONObject controlAc(String ipOrUrl, String state) throws Exception {
        String base = normalizeBaseUrl(ipOrUrl);
        if (base.isEmpty()) throw new Exception("ESP32 IP is not configured");
        return getJson(base + "/ac?state=" + state);
    }
}
