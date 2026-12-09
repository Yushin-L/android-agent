package dev.androidagent.probe;
import android.app.job.*;
import android.content.*;
import android.os.IBinder;
import java.util.*;
/** JobScheduler owns wake-up; a bound agent executes only the already-approved stored command. */
public final class NativeScheduleService extends JobService {
    private final Map<Integer,Connection> connections=new HashMap<>();
    private final class Connection implements ServiceConnection {
        final JobParameters params;AgentService agent;boolean ended;
        Connection(JobParameters p){params=p;}
        public void onServiceConnected(ComponentName n,IBinder binder){agent=((AgentService.LocalBinder)binder).service();if(ended)return;agent.runNativeSchedule(params.getExtras().getString("resource"),retry->{if(ended)return;ended=true;connections.remove(params.getJobId());unbindService(this);jobFinished(params,retry);});}
        public void onServiceDisconnected(ComponentName n){finish();}
        public void onNullBinding(ComponentName n){finish();}
        public void onBindingDied(ComponentName n){finish();}
        void finish(){if(ended)return;ended=true;if(agent!=null)agent.stopNativeSchedule(params.getExtras().getString("resource"));connections.remove(params.getJobId());try{unbindService(this);}catch(Exception ignored){}jobFinished(params,false);}
    }
    public boolean onStartJob(JobParameters p){Connection c=new Connection(p);connections.put(p.getJobId(),c);if(!bindService(new Intent(this,AgentService.class),c,Context.BIND_AUTO_CREATE)){connections.remove(p.getJobId());return false;}return true;}
    public boolean onStopJob(JobParameters p){Connection c=connections.remove(p.getJobId());if(c!=null){c.ended=true;if(c.agent!=null)c.agent.stopNativeSchedule(p.getExtras().getString("resource"));try{unbindService(c);}catch(Exception ignored){}}return false;}
    public void onDestroy(){for(Connection c:new ArrayList<>(connections.values()))c.finish();super.onDestroy();}
}
