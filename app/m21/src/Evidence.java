package dev.androidagent.lab;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/** Only fixed labels. Never persist exceptions, network identifiers, ports, prompts or screenshots here. */
final class Evidence {
    enum Event { PAIR, TLS, DISPLAY_START, CHROME_FRAME, MANUAL_INPUT, MODEL_FRAME, MODEL_INPUT,
        INPUT_REQUEST, INPUT_PREVIEW, INPUT_APPROVED, INPUT_CANCELLED,
        MODEL_READY, MODEL_UNAVAILABLE, OBSERVE_REQUEST, SCREEN_PREVIEW,
        WIFI_FRAME, CELL_FRAME, UPDATE, BOOT, AUTO_TLS, AUTO_STOP, REVOKED, CHANNEL,
        DISPLAY, CHROME_CONFLICT, LAUNCH, OWNER, FRAME, INPUT_UNCONFIRMED, STALE_FRAME, STOP }

    static void add(Context context,Event event) { append(context,event.name()); }
    static void add(Context context,LinkFailure failure) { append(context,failure.code()); }

    static void displayFailure(Context context,String code) {
        if (code.matches("START_(ENTRY|CONNECT|OPEN|WORKER|CONTEXT|IDENTITY|BRIDGE)|LINK_[A-Z]+_[A-Z]+"))
            append(context,code);
        else append(context,DisplayProtocol.failure(code));
    }

    private static synchronized void append(Context context,String label) {
        SharedPreferences p = context.getSharedPreferences("evidence",0);
        String[] events = p.getString("steps","").split(" · ");
        StringBuilder summary = new StringBuilder();
        for (int i=Math.max(0,events.length-31); i<events.length; i++)
            if (!events[i].isEmpty()) summary.append(events[i]).append(" · ");
        p.edit().putString("steps",summary.append(label).toString()).apply();
    }

    static void received(Context context,Event success,Step.FrameResult result) {
        if (result!=Step.FrameResult.OK) append(context,result.name());
        else if (success!=null) add(context,success);
        android.net.ConnectivityManager cm = context.getSystemService(android.net.ConnectivityManager.class);
        android.net.NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (n==null) return;
        if (n.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) add(context,Event.WIFI_FRAME);
        else if (n.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) add(context,Event.CELL_FRAME);
    }

    static String timeline(String steps) {
        return steps.replace(" · DISPLAY_START","\n\nDISPLAY_START");
    }

    static String summary(Context context) {
        String version = "";
        try { version = context.getPackageManager().getPackageInfo(context.getPackageName(),0).versionName; }
        catch (Exception ignored) {}
        return version+"  /  Android "+Build.VERSION.RELEASE+"\n"
                +timeline(context.getSharedPreferences("evidence",0).getString("steps","아직 기록이 없어요."));
    }
}
