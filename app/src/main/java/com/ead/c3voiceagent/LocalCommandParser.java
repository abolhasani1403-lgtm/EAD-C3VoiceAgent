package com.ead.c3voiceagent;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Ultra-fast on-device parser for direct Persian & English smart home commands.
 * Executes in <1ms without waiting for internet or API!
 * Returns null if the sentence is conversational/complex and should go to Gemini REST API.
 */
public class LocalCommandParser {

    public static JSONObject tryParse(String rawText) {
        if (rawText == null) return null;
        String t = rawText.trim().toLowerCase()
                .replace("ي", "ی")
                .replace("ك", "ک")
                .replace("\u200c", " ")
                .replaceAll("\\s+", " ");

        // Skip parser for compound sentences or questions so Gemini handles them naturally
        if (t.contains("؟") || t.contains("?") || t.contains(" و ") || t.contains("اگر") || (" " + t + " ").contains(" چرا ") || t.contains("چقدر")) {
            return null;
        }

        boolean mentionsLight = t.contains("چراغ") || t.contains("لامپ") || t.contains("light") || t.contains("led");
        boolean mentionsAc = t.contains("کولر") || t.contains("تهویه") || t.contains("ac") || t.contains("cooler");
        boolean mentionsDim = t.contains("شدت") || t.contains("نور") || t.contains("روشنایی") || t.contains("brightness") || t.contains("dim");

        boolean turnOn = t.contains("روشن") || t.contains("بزن") || t.contains("turn on") || t.endsWith(" on");
        boolean turnOff = t.contains("خاموش") || t.contains("قطع") || t.contains("turn off") || t.endsWith(" off");
        boolean dimDown = t.contains("کم") || t.contains("پایین") || t.contains("کاهش") || t.contains("dim") || t.contains("lower");
        boolean dimUp = t.contains("زیاد") || t.contains("بالا") || t.contains("افزایش") || t.contains("بیشتر") || t.contains("bright");

        try {
            JSONArray actions = new JSONArray();
            String reply = null;

            // AC direct command
            if (mentionsAc && !mentionsLight && !mentionsDim) {
                if (turnOn && !turnOff) {
                    actions.put(new JSONObject().put("device", "ac").put("state", "on"));
                    reply = "باشه، کولر روشن شد.";
                } else if (turnOff && !turnOn) {
                    actions.put(new JSONObject().put("device", "ac").put("state", "off"));
                    reply = "حله، کولر خاموش شد.";
                }
            }

            // Brightness step command
            if (actions.length() == 0 && (mentionsDim || mentionsLight)) {
                if (dimDown && !dimUp && !turnOff) {
                    actions.put(new JSONObject().put("device", "light").put("step", -25));
                    reply = "نور رو ۲۵ درصد کم کردم.";
                } else if (dimUp && !dimDown && !turnOn) {
                    actions.put(new JSONObject().put("device", "light").put("step", 25));
                    reply = "نور رو ۲۵ درصد زیاد کردم.";
                }
            }

            // Color direct command
            if (actions.length() == 0) {
                int[] rgb = matchColor(t);
                String colorName = matchColorName(t);
                if (rgb != null && (mentionsLight || t.split(" ").length <= 3)) {
                    actions.put(new JSONObject()
                            .put("device", "light")
                            .put("state", "on")
                            .put("r", rgb[0])
                            .put("g", rgb[1])
                            .put("b", rgb[2]));
                    reply = "چراغ " + colorName + " شد.";
                }
            }

            // Light on/off direct command
            if (actions.length() == 0 && mentionsLight && !mentionsAc) {
                if (turnOn && !turnOff) {
                    actions.put(new JSONObject().put("device", "light").put("state", "on"));
                    reply = "چراغ روشن شد.";
                } else if (turnOff && !turnOn) {
                    actions.put(new JSONObject().put("device", "light").put("state", "off"));
                    reply = "چراغ خاموش شد.";
                }
            }

            if (actions.length() > 0 && reply != null) {
                return new JSONObject()
                        .put("reply", reply)
                        .put("actions", actions)
                        .put("local", true);
            }
        } catch (Exception ignored) {}

        return null;
    }

    private static int[] matchColor(String t) {
        if (t.contains("قرمز") || t.contains("سرخ") || t.contains("red")) return new int[]{255, 0, 0};
        if (t.contains("آبی") || t.contains("ابي") || t.contains("blue")) return new int[]{0, 90, 255};
        if (t.contains("سبز") || t.contains("green")) return new int[]{0, 255, 40};
        if (t.contains("زرد") || t.contains("yellow")) return new int[]{255, 220, 0};
        if (t.contains("نارنجی") || t.contains("orange")) return new int[]{255, 95, 0};
        if (t.contains("بنفش") || t.contains("purple")) return new int[]{160, 0, 255};
        if (t.contains("صورتی") || t.contains("pink")) return new int[]{255, 40, 140};
        if (t.contains("فیروزه") || t.contains("cyan")) return new int[]{0, 230, 255};
        if (t.contains("سفید") || t.contains("white")) return new int[]{255, 255, 255};
        if (t.contains("آفتابی") || t.contains("گرم") || t.contains("warm")) return new int[]{255, 180, 90};
        return null;
    }

    private static String matchColorName(String t) {
        if (t.contains("قرمز") || t.contains("سرخ") || t.contains("red")) return "قرمز";
        if (t.contains("آبی") || t.contains("ابي") || t.contains("blue")) return "آبی";
        if (t.contains("سبز") || t.contains("green")) return "سبز";
        if (t.contains("زرد") || t.contains("yellow")) return "زرد";
        if (t.contains("نارنجی") || t.contains("orange")) return "نارنجی";
        if (t.contains("بنفش") || t.contains("purple")) return "بنفش";
        if (t.contains("صورتی") || t.contains("pink")) return "صورتی";
        if (t.contains("فیروزه") || t.contains("cyan")) return "فیروزه‌ای";
        if (t.contains("سفید") || t.contains("white")) return "سفید";
        if (t.contains("آفتابی") || t.contains("گرم") || t.contains("warm")) return "آفتابی";
        return "";
    }
}
