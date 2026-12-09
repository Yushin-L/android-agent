package dev.androidagent.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.widget.Toast;
import org.json.JSONObject;

/** Only a foreground native confirmation may consume and launch a shared intent. */
final class SharedIntentReview {
    final Activity activity;
    final JSONObject config, scope;

    private SharedIntentReview(Activity activity,JSONObject config,Uri uri)throws Exception{
        this.activity=activity;
        this.config=config;
        scope=new JSONObject();
        for(String key:new String[]{"chat","id","request"}){
            String id=uri.getQueryParameter(key);
            if(id==null||!java.util.UUID.fromString(id).toString().equals(id))throw new IllegalArgumentException();
            scope.put(key,id);
        }
    }
    static void open(Activity activity,JSONObject config,Uri uri){
        try{
            SharedIntentReview review=new SharedIntentReview(activity,config,uri);
            new Thread(review::review).start();
        }catch(Exception e){Toast.makeText(activity,"잘못된 요청입니다",Toast.LENGTH_SHORT).show();}
    }
    private JSONObject api(String action)throws Exception{
        return SharedPhone.api(config,action,new JSONObject(scope.toString()));
    }
    private void message(String text){
        activity.runOnUiThread(()->Toast.makeText(activity,text,Toast.LENGTH_SHORT).show());
    }
    private boolean visible(){
        return !activity.isFinishing()&&!activity.isDestroyed()&&activity.hasWindowFocus()
            &&!activity.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }
    private void review(){
        try{
            JSONObject args=IntentCapability.validate(api("intent_review").getJSONObject("intent"));
            String target=args.optString("packageName","Android 앱 선택 화면");
            String details="대상: "+target+"\n동작: "+args.optString("action","앱 열기");
            if(args.has("data"))details+="\n주소: "+args.getString("data");
            for(String key:new String[]{"mimeType","categories","extras"})if(args.has(key))details+="\n"+key+": "+args.get(key);
            final String description=details;
            activity.runOnUiThread(()->{
                if(!visible())return;
                new AlertDialog.Builder(activity).setTitle("이 요청으로 앱을 열까요?").setMessage(description)
                    .setPositiveButton("허용하고 열기",(d,w)->new Thread(()->allow(args)).start())
                    .setNegativeButton("거절",(d,w)->new Thread(()->{try{api("intent_decline");}catch(Exception e){message("요청 상태를 확인해 주세요");}}).start()).show();
            });
        }catch(Exception e){message("만료되었거나 지원하지 않는 인텐트입니다");}
    }
    private void allow(JSONObject args){
        try{api("intent_allow");}catch(Exception e){message("승인을 확인하지 못했습니다");return;}
        activity.runOnUiThread(()->{
            String outcome="failed";
            try{
                if(visible()){
                    new AndroidIntents(activity).dispatchActivity(activity,args);
                    outcome="dispatched";
                }else message("휴대폰 화면이 바뀌어 앱을 열지 않았습니다");
            }catch(ActivityNotFoundException e){outcome="unavailable";message("이 요청을 처리할 앱이 없습니다");}
            catch(Exception e){message("Android에서 앱을 열지 못했습니다");}
            final String status=outcome;
            new Thread(()->{
                for(int attempt=0;attempt<2;attempt++)try{
                    SharedPhone.api(config,"intent_receipt",new JSONObject(scope.toString()).put("outcome",status));return;
                }catch(Exception ignored){}
                message("실행 결과를 서버에 전달하지 못했습니다");
            }).start();
        });
    }
}
