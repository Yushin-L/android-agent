package dev.androidagent.probe;

import android.content.*;
import android.net.*;
import android.os.*;
import android.util.AtomicFile;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Bounded, app-private transport metadata only. No addresses, payloads or credentials. */
final class RemoteDiagnostics {
    private final AgentService service;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ConnectivityManager network;
    private final PowerManager power;
    private final AtomicFile file;
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private final ArrayDeque<JSONObject> events=new ArrayDeque<>();
    private final long started=System.currentTimeMillis();
    private boolean closed,host,attached,visible,available,validated,networkObserved;
    private Boolean blocked;
    private String transport="unknown";
    private Network current;
    private long tickAt,jsAt,sequence,lastSaved,lastSample;
    private long tickGap;
    private String pendingWrite;
    private boolean writing;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){record("power_changed");}
    };
    private final ConnectivityManager.NetworkCallback callback=new ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(Network value){current=value;networkObserved=true;available=true;validated=false;blocked=null;transport="unknown";record("network_available");}
        @Override public void onLost(Network value){if(!value.equals(current))return;current=null;available=false;validated=false;blocked=null;transport="none";record("network_lost");}
        @Override public void onCapabilitiesChanged(Network value,NetworkCapabilities caps){
            if(!value.equals(current))return;
            validated=caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            transport=caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)?"vpn":caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)?"wifi":caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)?"cellular":caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)?"ethernet":"other";
            record("network_capabilities");
        }
        @Override public void onBlockedStatusChanged(Network value,boolean valueBlocked){if(value.equals(current)){blocked=valueBlocked;record("network_blocked_changed");}}
    };
    RemoteDiagnostics(AgentService service){
        this.service=service;network=service.getSystemService(ConnectivityManager.class);power=service.getSystemService(PowerManager.class);
        file=new AtomicFile(new File(service.getNoBackupFilesDir(),"remote-diagnostics.json"));
        try{if(file.getBaseFile().length()<=131072){JSONObject previous=new JSONObject(new String(file.readFully(),StandardCharsets.UTF_8));JSONArray rows=previous.optJSONArray("events");if(rows!=null)for(int i=Math.max(0,rows.length()-64);i<rows.length();i++)events.add(rows.getJSONObject(i));JSONObject checkpoint=previous.optJSONObject("state");if(checkpoint!=null)events.add(checkpoint.put("event","last_checkpoint"));}}catch(Exception ignored){}
        record("service_created");
        IntentFilter filter=new IntentFilter();filter.addAction(Intent.ACTION_SCREEN_ON);filter.addAction(Intent.ACTION_SCREEN_OFF);filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)service.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);else service.registerReceiver(receiver,filter);
        try{network.registerDefaultNetworkCallback(callback,main);}catch(Exception ignored){record("network_observer_unavailable");}
        main.post(tick);
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(closed)return;
        long now=SystemClock.elapsedRealtime();tickGap=tickAt==0?0:now-tickAt;tickAt=now;
        if(host){
            if(tickGap>6000)record("native_tick_delayed");
            if(now-lastSample>=30000){lastSample=now;record("sample");}
            if(now-lastSaved>=10000){lastSaved=now;save();}
        }
        main.postDelayed(this,2000);
    }};
    void host(boolean value){host=value;attached=false;visible=false;jsAt=0;record(value?"host_created":"host_destroyed");}
    void screen(boolean isAttached,boolean isVisible){attached=isAttached;visible=isVisible;record("host_visibility");}
    long nextSequence(){return ++sequence;}
    void ack(long value){if(value>0&&value==sequence)jsAt=SystemClock.elapsedRealtime();}
    void record(String type){
        if(closed)return;
        try{JSONObject entry=state().put("event",type);events.add(entry);while(events.size()>80)events.removeFirst();save();}catch(Exception ignored){}
    }
    private JSONObject state()throws JSONException{
        long now=SystemClock.elapsedRealtime();
        return new JSONObject().put("at",System.currentTimeMillis()).put("elapsedMs",now).put("uptimeMs",SystemClock.uptimeMillis())
            .put("serviceStartedAt",started).put("serviceRunning",service.backgroundRunning()).put("hostAlive",host).put("hostAttached",attached).put("hostVisible",visible)
            .put("interactive",power.isInteractive()).put("deviceIdle",power.isDeviceIdleMode()).put("powerSave",power.isPowerSaveMode())
            .put("batteryExempt",power.isIgnoringBatteryOptimizations(service.getPackageName())).put("wakeHeld",service.remoteWakeHeld())
            .put("networkObserved",networkObserved).put("networkAvailable",available).put("networkValidated",validated).put("networkBlocked",blocked==null?JSONObject.NULL:blocked).put("transport",transport)
            .put("nativeTickGapMs",tickGap).put("nativeTickAgeMs",tickAt==0?JSONObject.NULL:now-tickAt).put("jsAckAgeMs",jsAt==0?JSONObject.NULL:now-jsAt);
    }
    JSONObject report(int limit){
        try{JSONArray rows=new JSONArray();int skip=Math.max(0,events.size()-limit),i=0;for(JSONObject row:events)if(i++>=skip)rows.put(row);
            return new JSONObject().put("schema",1).put("scope","power_network_lifecycle_only").put("appBuild",service.getPackageManager().getPackageInfo(service.getPackageName(),0).versionName).put("state",state()).put("events",rows);
        }catch(Exception ignored){return new JSONObject();}
    }
    private void save(){
        synchronized(this){pendingWrite=report(80).toString();if(writing)return;writing=true;}
        writer.execute(()->{while(true){String value;synchronized(this){value=pendingWrite;pendingWrite=null;if(value==null){writing=false;return;}}
            FileOutputStream out=null;try{out=file.startWrite();out.write(value.getBytes(StandardCharsets.UTF_8));file.finishWrite(out);}catch(Exception ignored){if(out!=null)file.failWrite(out);}
        }});
    }
    void close(){record("service_destroyed");closed=true;main.removeCallbacksAndMessages(null);try{service.unregisterReceiver(receiver);}catch(Exception ignored){}try{network.unregisterNetworkCallback(callback);}catch(Exception ignored){}writer.shutdown();}
}
