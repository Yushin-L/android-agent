package dev.androidagent.lab;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import java.io.IOException;

/** No network listener. Transfer one end of a socket pair once to our foreground launch. */
public final class Bridge extends ContentProvider {
    private static String ticket;
    private static ParcelFileDescriptor pending;
    private static long until;
    private static ScreenGate pendingGate;

    static synchronized ParcelFileDescriptor arm(String token,ScreenGate gate) throws IOException {
        if (pending != null) throw new IOException("BUSY");
        ParcelFileDescriptor[] pair = ParcelFileDescriptor.createSocketPair();
        pending = pair[1];
        pendingGate = gate;
        ticket = token;
        until = SystemClock.elapsedRealtime() + 12000;
        return pair[0];
    }

    static synchronized void disarm(String token) {
        if (token.equals(ticket)) {
            try { pending.close(); } catch (IOException ignored) {}
            ticket = null;
            pending = null;
            pendingGate = null;
        }
    }

    @Override public Bundle call(String method, String arg, Bundle ignored) {
        synchronized (Bridge.class) {
            if (Binder.getCallingUid() != 2000 || !"connect".equals(method) || ticket == null
                    || !ticket.equals(arg) || SystemClock.elapsedRealtime() >= until)
                throw new SecurityException();
            Bundle result = new Bundle();
            // Binder duplicates the fd. Close our copy after the reply has been marshalled.
            ParcelFileDescriptor copy = pending;
            result.putParcelable("channel", copy);
            result.putBinder("screenStatus",new ScreenStatus(pendingGate,Binder.getCallingPid()));
            pending = null;
            pendingGate = null;
            ticket = null;
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try { copy.close(); } catch (IOException ignoredClose) {}
            }, 1500);
            return result;
        }
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o) { throw new SecurityException(); }
    @Override public Uri insert(Uri u,ContentValues v) { throw new SecurityException(); }
    @Override public int update(Uri u,ContentValues v,String s,String[] a) { throw new SecurityException(); }
    @Override public int delete(Uri u,String s,String[] a) { throw new SecurityException(); }
    @Override public String getType(Uri u) { return null; }
}
