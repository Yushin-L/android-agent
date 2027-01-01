package dev.androidagent.lab;

import android.app.job.*;
import android.content.*;
import android.net.*;
import android.net.nsd.*;
import android.os.*;
import android.provider.Settings;
import io.github.muntashirakon.adb.LocalLink;
import java.net.NetworkInterface;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Check an already enabled, previously seen local endpoint only. Never launch a display. */
public final class Recovery extends BroadcastReceiver {
    static final int JOB = 2103;
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("m21",0); }

    static boolean wifi(Context context) {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
        return n!=null && n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    static int debugging(Context c) {
        try { return Settings.Global.getInt(c.getContentResolver(),"adb_wifi_enabled",-1); }
        catch (RuntimeException denied) { return -1; }
    }

    static void disable(Context context) {
        prefs(context).edit().remove("auto").remove("peer").remove("port").remove("report").apply();
        context.getSystemService(JobScheduler.class).cancel(JOB);
    }

    @Override public void onReceive(Context c, Intent intent) {
        boolean reboot = Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction());
        if (!reboot && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
        SharedPreferences p = prefs(c);
        if (!p.getBoolean("auto",false) || !p.contains("peer")) return;
        Evidence.add(c,reboot?Evidence.Event.BOOT:Evidence.Event.UPDATE);
        String event = reboot ? "재부팅" : "업데이트";
        p.edit().remove("port").putString("report",event+" 후 Wi-Fi 대기 중").apply();
        PersistableBundle extras = new PersistableBundle();
        extras.putString("event",event);
        JobInfo task = new JobInfo.Builder(JOB,new ComponentName(c,Check.class))
                .setRequiredNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
                .setExtras(extras).build();
        if (c.getSystemService(JobScheduler.class).schedule(task)!=JobScheduler.RESULT_SUCCESS)
            p.edit().putString("report",event+" 후 검사 예약 실패").apply();
    }

    public static final class Check extends JobService {
        private volatile LocalLink running;
        @Override public boolean onStartJob(JobParameters params) {
            SharedPreferences p = prefs(this);
            String pin = p.getString("peer","");
            if (!p.getBoolean("auto",false) || pin.isEmpty()) return false;
            LocalLink request = running = new LocalLink();
            new Thread(() -> {
                int port = -1;
                String result = "확인 불가 · 직접 연결하세요.";
                try (LocalLink ignored = request) {
                    if (!wifi(this) || debugging(this)!=1) throw new IllegalStateException();
                    int found = discover();
                    DeviceKey key = new DeviceKey();
                    if (running!=request || !wifi(this) || debugging(this)!=1) return;
                    request.check(found,key.key(),key.certificate());
                    if (pin.equals(request.peer())) {
                        port = found;
                        result = "동일한 로컬 TLS 응답 확인 · 화면은 중지 상태";
                    } else result = "기기 응답 변경 · 설정에서 연결 포트를 확인하세요.";
                } catch (Exception | LinkageError ignored) {
                    if (debugging(this)==0) result = "무선 디버깅 꺼짐 · 재활성화 안 함";
                } finally {
                    if (running==request && p.getBoolean("auto",false) && pin.equals(p.getString("peer",""))) {
                        Evidence.add(this,port>0?Evidence.Event.AUTO_TLS:Evidence.Event.AUTO_STOP);
                        p.edit().putString("report",params.getExtras().getString("event")+" 후 "+result)
                                .putInt("port",port).apply();
                        jobFinished(params,false);
                    }
                }
            },"M21 readiness").start();
            return true;
        }

        private int discover() throws Exception {
            NsdManager nsd = getSystemService(NsdManager.class);
            CompletableFuture<Integer> port = new CompletableFuture<>();
            AtomicBoolean resolving = new AtomicBoolean();
            NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
                public void onServiceFound(NsdServiceInfo info) {
                    if (port.isDone() || !resolving.compareAndSet(false,true)) return;
                    nsd.resolveService(info,new NsdManager.ResolveListener() {
                        public void onResolveFailed(NsdServiceInfo i,int code) { resolving.set(false); }
                        public void onServiceResolved(NsdServiceInfo i) {
                            try {
                                if (NetworkInterface.getByInetAddress(i.getHost())!=null &&
                                        LocalLink.parsePort(String.valueOf(i.getPort()))>0)
                                    port.complete(i.getPort());
                            } catch (Exception ignored) {} finally { resolving.set(false); }
                        }
                    });
                }
                public void onStartDiscoveryFailed(String s,int error) { port.complete(-1); }
                public void onStopDiscoveryFailed(String s,int error) {}
                public void onDiscoveryStarted(String s) {}
                public void onDiscoveryStopped(String s) {}
                public void onServiceLost(NsdServiceInfo i) {}
            };
            nsd.discoverServices("_adb-tls-connect._tcp.",NsdManager.PROTOCOL_DNS_SD,listener);
            try { return port.get(8,TimeUnit.SECONDS); }
            finally { port.cancel(false); nsd.stopServiceDiscovery(listener); }
        }

        @Override public boolean onStopJob(JobParameters params) {
            LocalLink request = running;
            running = null;
            if (request!=null) request.close();
            return false;
        }
    }
}
