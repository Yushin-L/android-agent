package dev.androidagent.probe;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Operations used by the paired phone's settings form. Never forwards arbitrary API actions. */
final class PhonePreferences {
    static JSONObject handle(AgentService service,JSONObject cfg,String action,JSONObject fields)throws Exception{
        switch(action){
            case "credential_legacy_status":
                return new JSONObject().put("count",service.legacyCredentials.list().length());
            case "credential_list":case "credential_create":case "credential_replace":case "credential_delete":
            case "schedule_create":case "schedule_edit":case "schedule_delete":
            case "schedule_pause":case "schedule_resume":case "schedule_run":
            case "remove_space":
                return SharedPhone.api(cfg,action,fields);
            case "device_info":
                android.os.PowerManager power=service.getSystemService(android.os.PowerManager.class);
                return new JSONObject().put("version",service.getPackageManager().getPackageInfo(service.getPackageName(),0).versionName)
                    .put("sdk",android.os.Build.VERSION.SDK_INT).put("runtime",service.runtimeVersion())
                    .put("running",service.backgroundRunning()).put("battery",power.isIgnoringBatteryOptimizations(service.getPackageName()))
                    .put("notifications",service.getSystemService(android.app.NotificationManager.class).areNotificationsEnabled())
                    .put("feedback",new FeedbackClient(service).connected());
            case "phone_account":
                service.refreshAccount();
                return new JSONObject().put("connected","ChatGPT 연결됨".equals(service.account));
            case "phone_models":case "phone_model_selection":case "save_phone_model":
                String owner=service.sharedPhone.workspaceForSettings(cfg.getString("origin"),fields.getString("space"));
                if(action.equals("save_phone_model"))service.setModel(owner,fields.getString("model"),fields.getString("effort"));
                JSONObject w=service.store.get(owner);
                JSONObject result=new JSONObject().put("selection",new JSONObject().put("model",w.optString("model")).put("effort",w.optString("effort")));
                if(action.equals("phone_models")){
                    JSONArray models=service.models(),choices=new JSONArray();
                    for(int i=0;i<models.length();i++){
                        JSONObject item=models.getJSONObject(i);
                        if(item.optBoolean("hidden"))continue;
                        JSONArray efforts=new JSONArray(),values=item.optJSONArray("supportedReasoningEfforts");
                        for(int j=0;values!=null&&j<values.length();j++)efforts.put(values.getJSONObject(j).getString("reasoningEffort"));
                        String id=item.getString("model");
                        choices.put(new JSONObject().put("id",id).put("name",item.optString("displayName",id))
                            .put("default",item.optBoolean("isDefault")).put("defaultEffort",item.optString("defaultReasoningEffort")).put("efforts",efforts));
                    }
                    result.put("models",choices);
                }
                return result;
            default:throw new IOException("지원하지 않는 설정입니다.");
        }
    }
}
