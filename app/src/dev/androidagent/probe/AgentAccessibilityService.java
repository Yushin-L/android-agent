package dev.androidagent.probe;
import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.graphics.Rect;
import android.os.*;
import android.view.accessibility.*;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** User-enabled public accessibility access. No coordinate replay or automatic settings activation. */
public final class AgentAccessibilityService extends AccessibilityService {
    static volatile AgentAccessibilityService current;
    private final ScreenLease leases=new ScreenLease();private final Map<String,Map<String,AccessibilityNodeInfo>> snapshots=new LinkedHashMap<>();
    protected void onServiceConnected(){current=this;}
    public void onAccessibilityEvent(AccessibilityEvent e){clear();}
    public void onInterrupt(){clear();}
    public void onDestroy(){if(current==this)current=null;clear();super.onDestroy();}
    private void clear(){leases.changed();for(Map<String,AccessibilityNodeInfo> nodes:snapshots.values())for(AccessibilityNodeInfo n:nodes.values())n.recycle();snapshots.clear();}
    private AccessibilityNodeInfo root(String expected)throws Exception{if(getSystemService(KeyguardManager.class).isKeyguardLocked())throw new IOException("SCREEN_LOCKED");AccessibilityNodeInfo root=getRootInActiveWindow();if(root==null)throw new IOException("SCREEN_UNAVAILABLE");if(!expected.equals(String.valueOf(root.getPackageName()))){root.recycle();throw new IOException("SCREEN_TARGET_APP_CHANGED");}return root;}
    private static boolean sensitive(AccessibilityNodeInfo n){return n.isPassword()||Build.VERSION.SDK_INT>=34&&n.isAccessibilityDataSensitive();}
    private static String text(CharSequence s){if(s==null)return "";String v=s.toString();return v.length()>512?v.substring(0,512):v;}
    JSONObject snapshot(DeviceCapabilities.Call c,String pkg)throws Exception{
        AccessibilityNodeInfo root=root(pkg);clear();String token=leases.create(c,pkg,System.currentTimeMillis());Map<String,AccessibilityNodeInfo> nodes=new LinkedHashMap<>();snapshots.put(token,nodes);JSONArray rows=new JSONArray();ArrayDeque<AccessibilityNodeInfo> queue=new ArrayDeque<>();queue.add(root);int bytes=0;
        try{while(!queue.isEmpty()&&rows.length()<200){AccessibilityNodeInfo n=queue.removeFirst();if(!pkg.equals(String.valueOf(n.getPackageName()))||!n.isVisibleToUser()){n.recycle();continue;}String id=UUID.randomUUID().toString();nodes.put(id,n);boolean privateNode=sensitive(n);Rect b=new Rect();n.getBoundsInScreen(b);JSONObject row=new JSONObject().put("id",id).put("class",String.valueOf(n.getClassName())).put("bounds",new JSONArray().put(b.left).put(b.top).put(b.right).put(b.bottom)).put("sensitive",privateNode).put("enabled",n.isEnabled()).put("clickable",!privateNode&&n.isClickable()).put("editable",!privateNode&&n.isEditable()).put("scrollable",!privateNode&&n.isScrollable());if(!privateNode)row.put("text",text(n.getText())).put("description",text(n.getContentDescription())).put("viewId",n.getViewIdResourceName()==null?"":n.getViewIdResourceName());rows.put(row);bytes+=row.toString().length();if(bytes>65536)break;
                // Do not traverse password/sensitive subtrees.
                if(!privateNode)for(int i=0;i<n.getChildCount()&&queue.size()<400;i++){AccessibilityNodeInfo child=n.getChild(i);if(child!=null)queue.add(child);}
            }return new JSONObject().put("snapshot",token).put("package",pkg).put("nodes",rows).put("truncated",!queue.isEmpty()).put("expiresInMs",15000).put("verification","accessibility_tree_only");
        }finally{for(AccessibilityNodeInfo n:queue)n.recycle();}
    }
    JSONObject act(DeviceCapabilities.Call c,JSONObject a)throws Exception{
        String pkg=a.getString("package"),snapshot=a.getString("snapshot");leases.require(c,snapshot,pkg,System.currentTimeMillis());AccessibilityNodeInfo root=root(pkg);int window=root.getWindowId();root.recycle();Map<String,AccessibilityNodeInfo> nodes=snapshots.get(snapshot);AccessibilityNodeInfo n=nodes==null?null:nodes.get(a.getString("node"));if(n==null||!n.refresh()||window!=n.getWindowId()||!pkg.equals(String.valueOf(n.getPackageName()))||!n.isVisibleToUser()||!n.isEnabled()||sensitive(n))throw new IOException("SCREEN_NODE_UNAVAILABLE");String action=a.getString("action");int code;Bundle data=new Bundle();switch(action){case "click":if(!n.isClickable())throw new IOException("SCREEN_ACTION_UNSUPPORTED");code=AccessibilityNodeInfo.ACTION_CLICK;break;case "input":if(!n.isEditable()||!a.has("text")||a.getString("text").length()>8192)throw new IOException("SCREEN_INPUT_INVALID");code=AccessibilityNodeInfo.ACTION_SET_TEXT;data.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,a.getString("text"));break;case "scroll_forward":case "scroll_backward":if(!n.isScrollable())throw new IOException("SCREEN_ACTION_UNSUPPORTED");code=action.equals("scroll_forward")?AccessibilityNodeInfo.ACTION_SCROLL_FORWARD:AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;break;default:throw new IOException("SCREEN_ACTION_UNSUPPORTED");}
        boolean accepted=n.performAction(code,data);clear();return new JSONObject().put("accepted",accepted).put("verification","action_dispatched_read_fresh_snapshot_to_verify");
    }
}
