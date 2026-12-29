package com.ead.c3voiceagent;
import org.junit.Test;
import org.json.*;
import static org.junit.Assert.*;
public class CommandGateTest {
    @Test public void colloquialCommands(){
        for(String raw:new String[]{"چراغو روشن کن","لطفاً کولرو خاموشش کن","لامپرو روشنکن لطفا","نور رو یه کم کم کن","كولر را خاموش کنین"}){
            String t=CommandGate.normalize(raw);
            assertTrue(t,CommandGate.valid(t,LocalCommandParser.tryParse(t).optJSONArray("actions")));
        }
    }
    @Test public void colloquialRefusals(){
        for(String raw:new String[]{"چراغو روشن نکن","کولرو خاموش کن؟","چرا چراغو روشن کن","اگه شد چراغو روشن کن"})
            assertFalse(raw,CommandGate.request(CommandGate.normalize(raw)));
    }
    @Test public void localCommands() throws Exception{
        for(String t:new String[]{"چراغ رو روشن کن","کولر را خاموش کن","چراغ رو قرمز کن","نور را کم کن"})
            {
                JSONObject result=LocalCommandParser.tryParse(t);
                assertNotNull(t,result);
                assertTrue(t,CommandGate.valid(t,result.getJSONArray("actions")));
            }
    }
    @Test public void whyIsNotLamp(){
        for(String t:new String[]{"چرا چراغ روشن", "کولر چرا خاموش"}){
            assertNull(t,LocalCommandParser.tryParse(t));
            assertFalse(t,CommandGate.request(t));
        }
    }
    @Test public void rejectInjectedActions(){
        JSONArray a=LocalCommandParser.tryParse("چراغ رو روشن کن").optJSONArray("actions");
        for(String t:new String[]{"چراغ رو روشن نکن","نگفتم چراغ رو روشن کن","کولر رو روشن کن","چراغ رو خاموش کن","چراغ روشن است"})
            assertFalse(t,CommandGate.valid(t,a));
        assertFalse(CommandGate.valid("چراغ رو روشن کن",a.put(a.optJSONObject(0))));
    }
    @Test public void rejectWrongStatus() throws Exception {
        JSONObject a=new JSONObject().put("device","ac").put("state","off");
        assertFalse(CommandGate.confirmed(a,new JSONObject().put("ac","on")));
    }
}
