package com.ead.c3voiceagent;

import java.util.*;
import org.json.*;

/** The model can propose a change, never grant authority or add a device. */
final class CommandGate {
    private static final String LAMP="چراغ|لامپ|نور|روشنایی", AC="کولر|تهویه";
    private static final String COLORS="قرمز|سرخ|آبی|سبز|نارنجی|زرد|بنفش|صورتی|فیروزه|سفید|آفتابی|گرم";
    private static boolean has(String t,String words){return (" "+t+" ").matches(".* (?:"+words+") .*");}
    static String normalize(String raw){
        return raw.replace('ي','ی').replace('ك','ک').replace('‌',' ')
            .replaceAll("[ًَُِّْ،,!.]"," ").trim().replaceAll("\\s+"," ")
            .replaceAll("(?<!\\S)(چراغ|لامپ|کولر|نور|تهویه)(?:و|رو)(?= |$)","$1 رو")
            .replaceAll("(?<!\\S)(روشن|خاموش)(?:ش|شون)?(کن|بکن|کنید)(?= |$)","$1 $2")
            .replaceAll("(?<!\\S)(روشن|خاموش)ش(?= |$)","$1")
            .replaceAll("^لطفا | لطفا$","").replaceAll(" کنین$"," کنید")
            .replaceAll(" (یه کم|یکم|یه ذره) (کم|زیاد) "," $2 ");
    }
    static boolean request(String t){
        if(t.length()>100||t.matches(".*(نکن|نزن|نباش|نمی|نشه|نذار|ندار|نگیر|نباید|اگر|مثلا|چطور|آیا|وضعیت|میشه|است|بود|بگو|؟|\\?).*"))return false;
        String vocabulary=LAMP+"|"+AC+"|"+COLORS+"|رو|را|لطفا|و|کن|بکن|کنید|بذار|بگذار|بزن|بشه|بده|بیار|روشن|خاموش|شدت|رنگ|کم|زیاد|پایین|بالا|بیشتر|کمتر|افزایش|کاهش|روی|به|درصد|[۰-۹0-9]+|بیست|پنج|پنجاه|هفتاد|صد";
        for(String word:t.split(" +"))if(!word.matches(vocabulary))return false;
        if(!has(t,LAMP+"|"+AC))return false;
        return t.matches(".* (کن|بکن|کنید|بذار|بگذار|بزن|بشه|بده|بیار|روشن|خاموش)$");
    }
    static boolean valid(String t,JSONArray list){
        if(!request(t)||list.length()<1||list.length()>2)return false;
        Set<String> seen=new HashSet<>();
        String[] parts=t.split(" و (?=(?:کولر|تهویه|چراغ|لامپ|نور|روشنایی) )");
        if(parts.length!=list.length())return false;
        for(int i=0;i<list.length();i++){
            JSONObject a=list.optJSONObject(i);if(a==null)return false;
            String d=a.optString("device"),s=a.optString("state","");
            boolean ac="ac".equals(d);String phrase=parts[i];
            if(!seen.add(d)||(!ac&&!d.equals("light"))||!has(phrase,ac?AC:LAMP)||has(phrase,ac?LAMP:AC))return false;
            boolean on=has(phrase,"روشن"),off=has(phrase,"خاموش");
            if(on&&off||on&&!s.equals("on")||off&&!s.equals("off"))return false;
            if(ac||off||on&&!has(phrase,COLORS+"|درصد|کم|زیاد")){
                if(!(on||off)||a.length()!=2)return false;
                continue;
            }
            if(!s.isEmpty()&&!s.equals("on"))return false;
            for(Iterator<String> keys=a.keys();keys.hasNext();){
                String k=keys.next();if(k.equals("device")||k.equals("state"))continue;
                if(!k.matches("r|g|b|brightness|step")||!(a.opt(k) instanceof Number))return false;
                double n=a.optDouble(k);
                if(n!=Math.rint(n)||n>(k.length()==1?255:100)||n<(k.equals("step")?-100:k.equals("brightness")?1:0))return false;
            }
            boolean color=a.has("r")||a.has("g")||a.has("b"),step=a.has("step"),bright=a.has("brightness");
            if(!color&&!bright&&!step||step&&bright)return false;
            if(color&&(!has(phrase,COLORS)||!a.has("r")||!a.has("g")||!a.has("b")))return false;
            if(bright&&!has(phrase,"درصد"))return false;
            if(step&&(Math.abs(a.optInt("step"))!=25||!has(phrase,a.optInt("step")>0?"زیاد|بالا|افزایش|بیشتر":"کم|پایین|کاهش|کمتر")))return false;
        }
        return true;
    }
    static boolean confirmed(JSONObject a,JSONObject state){
        if(state==null||!state.has(a.optString("device")))return false;
        if(a.has("state")&&!a.optString("state").equals(state.optString(a.optString("device"))))return false;
        for(String k:new String[]{"r","g","b","brightness"})if(a.has(k)&&a.optInt(k)!=state.optInt(k,-1))return false;
        return !a.has("step")||state.has("brightness")&&"on".equals(state.optString("light"));
    }
}
