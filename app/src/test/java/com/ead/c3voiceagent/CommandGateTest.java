package com.ead.c3voiceagent;
import org.junit.Test;
import org.json.*;
import static org.junit.Assert.*;
public class CommandGateTest {
    @Test public void localCommands(){
        for(String t:new String[]{"چراغ رو روشن کن","کولر را خاموش کن","چراغ رو قرمز کن","نور را کم کن"})
            assertTrue(t,CommandGate.valid(t,LocalCommandParser.tryParse(t).optJSONArray("actions")));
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
