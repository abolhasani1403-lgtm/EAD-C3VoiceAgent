package com.ead.c3voiceagent;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.speech.tts.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends AppCompatActivity {
    private static final String SECRET="api.encrypted";
    private static final String MODEL="google_control", IP="esp_ip", TALK="speak_reply", FAST="fast_local";
    private final ExecutorService audio=Executors.newSingleThreadExecutor(), io=Executors.newSingleThreadExecutor();
    private final PersianVoice voice=new PersianVoice();
    private final Esp32Client esp=new Esp32Client();
    private final Handler main=new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private GeminiRestAgent conversation;
    private AlertDialog settings;
    private ReplyVoice cloud;
    private final ExecutorService playback=Executors.newSingleThreadExecutor();
    private TextToSpeech tts;
    private boolean canSpeak,continuous,busy,foreground;
    private volatile int turn;

    private TextView status,hint,log,lamp,ac;
    private Button mic,loop;
    private JSONObject state=new JSONObject();

    private final ActivityResultLauncher<Intent> unlock=registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),r->{
        if(r.getResultCode()==RESULT_OK&&!isFinishing()&&!isDestroyed())openSettings();
        else hint.setText("تنظیمات قفل است");
    });
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);

        setContentView(R.layout.activity_main);
        prefs=getSharedPreferences("c3_voice_prefs_v23",MODE_PRIVATE);

        if(prefs.contains("google_api_key"))try{
            String key=prefs.contains(SECRET)?prefs.getString(SECRET,""):PrivateSettings.seal(SECRET,prefs.getString("google_api_key",""));
            prefs.edit().putString(SECRET,key).remove("google_api_key").apply();
        }catch(Exception ignored){}
        status=findViewById(R.id.tvConnectionStatus);hint=findViewById(R.id.tvMicHint);log=findViewById(R.id.tvLog);
        log.setSaveEnabled(false);lamp=findViewById(R.id.tvLightStatus);ac=findViewById(R.id.tvAcStatus);
        mic=findViewById(R.id.btnMicToggle);loop=findViewById(R.id.btnLive);
        mic.setOnClickListener(v->toggle(false));loop.setOnClickListener(v->toggle(true));
        findViewById(R.id.btnSettings).setOnClickListener(v->authenticate());
        findViewById(R.id.btnClearLog).setOnClickListener(v->{stopVoice();log.setText("");});
        hint.setOnLongClickListener(v->{lock();return true;});
        tts=new TextToSpeech(this,s->main.post(()->{
            if(s!=TextToSpeech.SUCCESS||isDestroyed()||tts==null)return;
            try{
                Set<Voice> voices=tts.getVoices();
                if(voices!=null)for(Voice v:voices)if("fa".equals(v.getLocale().getLanguage())&&!v.isNetworkConnectionRequired()&&!v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)){
                    canSpeak=tts.setVoice(v)==TextToSpeech.SUCCESS;if(canSpeak)break;
                }
            }catch(RuntimeException ignored){}
        }));
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
            public void onStart(String id){}
            public void onDone(String id){main.post(()->{if(id.equals("u"+turn))finishTurn(turn);});}
            public void onError(String id){main.post(()->{if(id.equals("u"+turn)){append("صدا","خطای موتور فارسی گوشی");finishTurn(turn);}});}
        });
        refresh();idle();
    }
    private void authenticate(){
        lock();KeyguardManager kg=getSystemService(KeyguardManager.class);
        Intent i=kg!=null&&kg.isDeviceSecure()?kg.createConfirmDeviceCredentialIntent("مدیریت خانه","قفل گوشی را تأیید کنید"):null;
        if(i==null){hint.setText("برای مدیریت، قفل امن گوشی لازم است");return;}
        unlock.launch(i);
    }
    private void lock(){
        stopVoice();log.setText("");
        if(settings!=null)settings.dismiss();
    }
    @Override protected void onResume(){super.onResume();foreground=true;}
    @Override protected void onPause(){foreground=false;lock();super.onPause();}
    @Override protected void onDestroy(){
        main.removeCallbacksAndMessages(null);audio.execute(voice::close);audio.shutdown();io.shutdownNow();
        playback.shutdownNow();tts.shutdown();super.onDestroy();
    }
    private boolean micReady(){return !busy&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;}
    private void idle(){
        busy=false;continuous=false;mic.setEnabled(true);loop.setEnabled(true);
        mic.setText("فرمان تکی");loop.setText("گفت‌وگوی پیوسته");
        mic.setBackgroundResource(R.drawable.mic_btn_idle);loop.setBackgroundResource(R.drawable.mic_btn_idle);
        conversation=null;
        hint.setText("برای شروع، فرمان تکی یا گفت‌وگوی پیوسته را بزنید");
    }
    private void stopVoice(){++turn;if(cloud!=null){cloud.cancel();cloud=null;}if(tts!=null)tts.stop();idle();}
    private void toggle(boolean repeat){
        if(busy){stopVoice();return;}
        if(!micReady()){requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},21);return;}
        conversation=new GeminiRestAgent();
        continuous=repeat;busy=true;Button active=repeat?loop:mic;
        active.setText("توقف");active.setBackgroundResource(repeat?R.drawable.live_active:R.drawable.mic_btn_active);
        (repeat?mic:loop).setEnabled(false);listen();
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] r){
        super.onRequestPermissionsResult(code,p,r);
        if(code==21)hint.setText(micReady()?"میکروفون آماده است":"مجوز میکروفون داده نشد");
    }
    private void listen(){
        if(!foreground||!busy)return;
        final int t=++turn;
        hint.setText("آماده‌سازی گفتار فارسی روی گوشی…");
        main.postDelayed(()->{if(t==turn){stopVoice();append("زمان","مهلت پاسخ تمام شد");hint.setText("مهلت پاسخ تمام شد");}},120000);
        audio.execute(()->{
            try{
                String text=voice.listen(getApplicationContext(),new PersianVoice.Turn(){
                    public boolean active(){return turn==t;}
                    public void ready(){main.post(()->{if(t==turn)hint.setText("در حال شنیدن • فارسی صحبت کنید");});}
                });
                main.post(()->{
                    if(t!=turn||!foreground||text==null)return;
                    if(!hasWindowFocus()){stopVoice();return;}
                    if(text.isEmpty()){if(!continuous)append("گفتار","متنی تشخیص داده نشد؛ دوباره صحبت کنید");finishTurn(t);return;}
                    if(text.matches("(پایان گفتگو|پایان گفت و گو|توقف گفتگو|خداحافظ)")){stopVoice();return;}
                    append("شما",text);handle(t,CommandGate.normalize(text));
                });
            }catch(Exception|LinkageError e){main.post(()->{if(t==turn){stopVoice();hint.setText("خطای موتور گفتار یا میکروفون: "+e.getClass().getSimpleName());}});}
        });
    }
    private void finishTurn(int t){
        if(turn!=t)return;int next=++turn;
        if(!continuous){idle();return;}
        hint.setText("نوبت بعدی…");main.postDelayed(()->{if(turn==next)listen();},500);
    }
    private void append(String who,String text){
        String s=log.getText()+"\n"+who+": "+text;log.setText(s.substring(Math.max(0,s.length()-3000)));
    }
    private void reply(int t,String text){
        if(turn!=t||!foreground)return;
        append("دستیار",text);hint.setText("پاسخ دستیار");
        if(!prefs.getBoolean(TALK,true)){finishTurn(t);return;}
        speak(t,text,prefs.getInt("engine71",0));
    }
    private void speak(int t,String text,int mode){
        if(t!=turn||!foreground)return;
        if(mode>=2){
            try{if(canSpeak&&tts.speak(text,TextToSpeech.QUEUE_FLUSH,null,"u"+t)==TextToSpeech.SUCCESS)return;}
            catch(RuntimeException ignored){}
            append("صدا","صدای آفلاین فارسی گوشی در دسترس نیست");finishTurn(t);return;
        }
        String api;
        try{api=key();}catch(Exception e){api="";}
        if(api.isEmpty()){append("صدا","برای صدای آنلاین کلید Gemini لازم است");speak(t,text,2);return;}
        final String token=api;
        boolean live=mode==0;
        String model=live?prefs.getString("live71",ReplyVoice.LIVE):prefs.getString("flash71",ReplyVoice.FLASH);
        hint.setText("در حال تولید صدا • "+model);
        ReplyVoice task=new ReplyVoice();cloud=task;
        playback.execute(()->{
            String error=task.speak(live,token,model,text);
            main.post(()->{
                if(turn!=t||!foreground)return;
                cloud=null;
                if(error==null){append("صدا",model+" • پایان پخش");finishTurn(t);}
                else{append("صدا",model+" • "+error);speak(t,text,mode+1);}
            });
        });
    }
    private String key() throws Exception{return PrivateSettings.open(SECRET,prefs.getString(SECRET,""));}
    private void handle(int t,String text){
        hint.setText("در حال پردازش…");
        boolean explicit=text.startsWith("یادت باشه ")||text.startsWith("به خاطر بسپار ");
        if(explicit){reply(t,"در حالت عمومی حافظه شخصی ذخیره نمی‌شود");return;}
        boolean command=CommandGate.request(text);
        if(command&&prefs.getBoolean(FAST,true)){
            JSONObject local=LocalCommandParser.tryParse(text);
            if(local!=null&&CommandGate.valid(text,local.optJSONArray("actions"))){process(t,text,local);return;}
        }
        String api;
        try{api=key();}catch(Exception e){reply(t,"کلید قابل خواندن نیست");return;}
        if(api.isEmpty()){reply(t,"کلید Gemini تنظیم نشده است");return;}
        String model=prefs.getString(MODEL,"gemini-3.5-flash-lite");
        JSONObject snapshot=state;
        GeminiRestAgent agent=conversation;
        io.execute(()->{
            if(turn!=t)return;
            try{
                JSONObject response=agent.send("",api,model,text,snapshot);
                main.post(()->{if(t==turn)process(t,text,response);});
            }catch(Exception e){String reason=e instanceof java.net.SocketTimeoutException?"اتمام مهلت":e.getClass()==Exception.class?e.getMessage():e.getClass().getSimpleName();main.post(()->reply(t,"خطای Gemini: "+reason));}
        });
    }
    private void process(int t,String text,JSONObject result){
        if(t!=turn||!foreground)return;
        JSONArray actions=result.optJSONArray("actions");
        if(actions==null){reply(t,"پاسخ نامعتبر است");return;}
        if(actions.length()==0){reply(t,result.optString("reply","پاسخی دریافت نشد"));return;}
        if(!CommandGate.valid(text,actions)){reply(t,CommandGate.request(text)?"پیشنهاد مدل با دستگاه، تعداد یا جزئیات فرمان سازگار نبود؛ اجرا نشد":"فرمان صریح تشخیص ندادم. مثلاً بگو چراغ رو روشن کن");return;}
        String ip=prefs.getString(IP,"");
        if(ip.isEmpty()){reply(t,"آدرس برد تنظیم نشده است");return;}
        io.execute(()->{
            try{
                for(int i=0;i<actions.length();i++){
                    if(turn!=t||!ip.equals(prefs.getString(IP,""))){main.post(()->reply(t,"اجرا متوقف شد؛ وضعیت برد را بررسی کنید"));return;}
                    JSONObject a=actions.getJSONObject(i);
                    String power=a.optString("state","");
                    JSONObject st="ac".equals(a.optString("device"))?esp.controlAc(ip,power):esp.controlLight(ip,power,num(a,"r"),num(a,"g"),num(a,"b"),num(a,"brightness"),num(a,"step"));
                    if(!CommandGate.confirmed(a,st))throw new IllegalStateException();
                    main.post(()->{if(t==turn)update(st);});
                }
                main.post(()->reply(t,"برد اجرای فرمان را تأیید کرد"));
            }catch(Exception e){main.post(()->{if(t==turn){reply(t,"اجرای کامل تأیید نشد؛ وضعیت برد را بررسی کنید");refresh();}});}
        });
    }
    private static Integer num(JSONObject a,String k){return a.isNull(k)?null:Integer.valueOf(a.optInt(k));}
    private void refresh(){
        String ip=prefs.getString(IP,"");state=new JSONObject();lamp.setText("نامشخص");ac.setText("نامشخص");
        status.setText(ip.isEmpty()?"برد تنظیم نشده":"بررسی اتصال…");if(ip.isEmpty())return;
        io.execute(()->{try{JSONObject s=esp.getStatus(ip);main.post(()->{if(ip.equals(prefs.getString(IP,"")))update(s);});}
            catch(Exception e){main.post(()->{if(ip.equals(prefs.getString(IP,"")))status.setText("برد در دسترس نیست");});}});
    }
    private void update(JSONObject s){
        state=s;status.setText("برد متصل است");boolean on="on".equals(s.optString("light"));
        lamp.setText((on?"روشن":"خاموش")+" | "+s.optInt("brightness")+"٪");ac.setText("on".equals(s.optString("ac"))?"روشن":"خاموش");
        GradientDrawable dot=(GradientDrawable)findViewById(R.id.viewLightDot).getBackground().mutate();
        dot.setColor(on?Color.rgb(s.optInt("r"),s.optInt("g"),s.optInt("b")):Color.DKGRAY);
    }
    private void openSettings(){
        View v=getLayoutInflater().inflate(R.layout.dialog_settings,null);
        EditText api=v.findViewById(R.id.etApiKey),ip=v.findViewById(R.id.etEspIp),model=v.findViewById(R.id.etModelName);
        try{api.setText(key());}catch(Exception e){api.setHint("کلید را دوباره وارد کنید");}
        ip.setText(prefs.getString(IP,"192.168.1.50"));model.setText(prefs.getString(MODEL,"gemini-3.5-flash-lite"));
        CheckBox fast=v.findViewById(R.id.cbFastLocal),talk=v.findViewById(R.id.cbSpeakReply);

        fast.setChecked(prefs.getBoolean(FAST,true));talk.setChecked(prefs.getBoolean(TALK,true));
        Spinner engine=v.findViewById(R.id.engine);
        engine.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"خودکار: Live سپس Flash سپس گوشی","Flash TTS سپس گوشی","فقط صدای آفلاین گوشی"}));
        engine.setSelection(prefs.getInt("engine71",0));
        EditText live=v.findViewById(R.id.liveModel),flash=v.findViewById(R.id.flashModel);
        live.setText(prefs.getString("live71",ReplyVoice.LIVE));flash.setText(prefs.getString("flash71",ReplyVoice.FLASH));
        settings=new AlertDialog.Builder(this).setTitle("تنظیمات خانه").setView(v).setNegativeButton("انصراف",null).setPositiveButton("ذخیره",null).create();
        settings.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);settings.show();
        View.OnClickListener save=button->{
            String host=ip.getText().toString().trim();
            if(!host.isEmpty()&&!android.util.Patterns.IP_ADDRESS.matcher(host).matches()){ip.setError("فقط IP برد بدون http وارد شود");return;}
            try{prefs.edit().putString(SECRET,PrivateSettings.seal(SECRET,api.getText().toString().trim())).remove("google_api_key")
                .putInt("engine71",engine.getSelectedItemPosition())
                .putString("live71",live.getText().toString().trim().isEmpty()?ReplyVoice.LIVE:live.getText().toString().trim())
                .putString("flash71",flash.getText().toString().trim().isEmpty()?ReplyVoice.FLASH:flash.getText().toString().trim())
                .putString(IP,host).putString(MODEL,model.getText().toString().trim()).putBoolean(FAST,fast.isChecked()).putBoolean(TALK,talk.isChecked())
                .apply();}
            catch(Exception e){api.setError("خطای ذخیره امن");return;}
            settings.dismiss();refresh();
        };
        settings.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(save);

    }
}
