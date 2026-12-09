package dev.androidagent.probe;
import android.content.*;
import android.media.projection.MediaProjectionManager;
import android.provider.Settings;
import java.io.IOException;
import org.json.*;

final class AndroidScreen implements DeviceCapabilities.Backend {
    private final Context context;private final AndroidSdkPlatform platform;private final NativeJobs jobs;private final WorkspaceFiles files;
    AndroidScreen(Context context,AndroidSdkPlatform platform,NativeJobs jobs,WorkspaceFiles files){this.context=context;this.platform=platform;this.jobs=jobs;this.files=files;}
    public String id(){return "android.screen";}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("version",1).put("status","ready").put("accessibilityEnabled",AgentAccessibilityService.current!=null).put("capture","fresh system consent for every single frame; no persistent projection token").put("operations",new JSONArray()
        .put(NativeContract.operation("status","Read service activation and one-shot capture status."))
        .put(NativeContract.operation("enable_accessibility","Open Android accessibility settings on explicit user request. The user must enable the service; agent cannot toggle it."))
        .put(NativeContract.operation("snapshot","Read current visible target package's accessibility tree. Password/sensitive nodes are redacted; limited to 200 nodes, expires in 15 seconds.","package:string"))
        .put(NativeContract.operation("act","Use a fresh snapshot node: action=click/input/scroll_forward/scroll_backward. Re-read the tree to verify. No coordinate replay.","package:string","snapshot:string","node:string","action:string","text?:string"))
        .put(NativeContract.operation("capture","Prompt for system screen-sharing consent and capture one PNG to this workspace. Result job's data contains capture jobId; poll that ID. Protected content may be blank.")));}
    public JSONObject execute(DeviceCapabilities.Call call,String op,JSONObject a)throws Exception{
        NativeContract.check(describe(call),op,a);if(op.equals("status"))return new JSONObject().put("status","read").put("accessibilityEnabled",AgentAccessibilityService.current!=null).put("captureActive",NativeCaptureService.active());DeviceCapabilities.Call c=platform.retain(call);
        if(op.equals("enable_accessibility"))return platform.startActivity(c,new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),120000,jobs,(id,v)->JSONObject.NULL);
        if(op.equals("capture")){
            Intent prompt=context.getSystemService(MediaProjectionManager.class).createScreenCaptureIntent();
            return platform.startConsent(c,prompt,120000,jobs,(requestId,value)->{if(!(value instanceof Intent))return new JSONObject().put("cancelled",true);String id=jobs.create(c,"screen_capture",30000);try{NativeCaptureService.prepare(context,c,jobs,id,files,(Intent)value);}catch(Exception e){jobs.fail(id,NativeJobs.error(e));}return new JSONObject().put("jobId",id);});
        }
        return NativeContract.ready(jobs.submit(c,"screen_"+op,10000,id->platform.onMain(jobs,id,ignored->{AgentAccessibilityService service=AgentAccessibilityService.current;if(service==null)throw new IOException("ACCESSIBILITY_USER_ENABLE_REQUIRED");if(op.equals("snapshot"))return service.snapshot(c,a.getString("package"));return service.act(c,a);})));}
}
