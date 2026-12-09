package dev.androidagent.probe;
import java.io.IOException;
import java.util.*;
/** Short-lived screen snapshots are tied to workspace, session, package and screen revision. */
public final class ScreenLease {
    private static final class Lease {final String workspace,session,pkg;final long epoch,until;Lease(DeviceCapabilities.Call c,String pkg,long epoch,long now){workspace=c.workspace;session=c.session;this.pkg=pkg;this.epoch=epoch;until=now+15000;}}
    private final Map<String,Lease> leases=new LinkedHashMap<>();private long epoch;
    public synchronized void changed(){epoch++;leases.clear();}
    public synchronized String create(DeviceCapabilities.Call c,String pkg,long now){if(leases.size()>=8)leases.remove(leases.keySet().iterator().next());String id=UUID.randomUUID().toString();leases.put(id,new Lease(c,pkg,epoch,now));return id;}
    public synchronized void require(DeviceCapabilities.Call c,String id,String pkg,long now)throws IOException{Lease l=leases.get(id);if(l==null||!l.workspace.equals(c.workspace)||!l.session.equals(c.session)||!l.pkg.equals(pkg)||l.epoch!=epoch||l.until<now)throw new IOException("SCREEN_SNAPSHOT_STALE_OR_NOT_OWNED");if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");}
}
