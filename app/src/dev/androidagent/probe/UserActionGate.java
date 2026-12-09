package dev.androidagent.probe;

/** Wait for the approval dialog to release focus; never dispatch after leaving the screen. */
public final class UserActionGate {
    public enum Decision { WAIT, READY, STOP }
    private final long deadline;
    private boolean finished;
    public UserActionGate(long now){deadline=now+1500;}
    public Decision step(long now,boolean active,boolean focused){
        if(finished)return Decision.STOP;
        if(!active||now>=deadline){finished=true;return Decision.STOP;}
        if(!focused)return Decision.WAIT;
        finished=true;return Decision.READY;
    }
}
