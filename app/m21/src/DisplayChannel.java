package dev.androidagent.lab;

import android.app.ActivityManager;
import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import java.io.IOException;

/** Called only by the signed, user-started display worker. No app ActivityThread is registered
 * for a shell command. Use the provider lifecycle of Android's content command (API 36). */
final class DisplayChannel {
    private static final String AUTHORITY = Signer.APPLICATION_ID + ".bridge";
    private static final int OWNER_USER = 0;

    final ParcelFileDescriptor fd;
    final IBinder screenStatus;

    private DisplayChannel(ParcelFileDescriptor fd,IBinder screenStatus) {
        this.fd = fd;
        this.screenStatus = screenStatus;
    }

    static DisplayChannel connect(String ticket) throws Exception {
        int uid = android.os.Process.myUid();
        if (uid!=2000 || !ticket.matches("[0-9a-f]{32}")) throw new SecurityException();
        Class<?> api = Class.forName("android.app.IActivityManager");
        Object service = ActivityManager.class.getMethod("getService").invoke(null);
        IBinder token = new Binder();
        Object holder = api.getMethod("getContentProviderExternal",
                String.class,int.class,IBinder.class,String.class)
                .invoke(service,AUTHORITY,OWNER_USER,token,"M21 Chrome");
        if (holder==null) throw new IOException();
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            AttributionSource caller = new AttributionSource.Builder(uid)
                    .setPackageName("com.android.shell").build();
            Bundle result = (Bundle)Class.forName("android.content.IContentProvider")
                    .getMethod("call",AttributionSource.class,String.class,String.class,String.class,Bundle.class)
                    .invoke(provider,caller,AUTHORITY,"connect",ticket,null);
            ParcelFileDescriptor fd = result==null ? null : result.getParcelable("channel",ParcelFileDescriptor.class);
            if (fd==null) throw new IOException();
            return new DisplayChannel(fd,result.getBinder("screenStatus"));
        } finally {
            api.getMethod("removeContentProviderExternalAsUser",String.class,IBinder.class,int.class)
                    .invoke(service,AUTHORITY,token,OWNER_USER);
        }
    }
}
