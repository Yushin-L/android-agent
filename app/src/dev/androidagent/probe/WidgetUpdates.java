package dev.androidagent.probe;
import android.os.*;
import java.util.concurrent.*;

/** Throttled projection on a dedicated worker; no model requests or main-thread disk writes. */
final class WidgetUpdates {
    private final AgentService service;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private boolean scheduled,closed;
    WidgetUpdates(AgentService service){this.service=service;}
    synchronized void changed(){if(closed||scheduled)return;scheduled=true;main.postDelayed(()->{synchronized(this){scheduled=false;if(closed)return;worker.execute(()->WidgetState.publish(service,service.backgroundRunning()));}},1000);}
    synchronized void close(){closed=true;main.removeCallbacksAndMessages(null);worker.execute(()->WidgetState.publish(service,false));worker.shutdown();}
}
