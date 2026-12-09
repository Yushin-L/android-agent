package dev.androidagent.probe;
import java.util.*;

/** Tracks notification ownership independently from completed-result notifications. */
public final class AttentionState {
    private final Map<String,String> shown=new HashMap<>();
    public AttentionState(Collection<String> restored){for(String session:restored)shown.put(session,"");}
    public synchronized Map<String,Boolean> reconcile(Map<String,String> pending){
        Map<String,Boolean> changes=new TreeMap<>();
        for(String session:shown.keySet())if(!pending.containsKey(session))changes.put(session,false);
        for(Map.Entry<String,String> entry:pending.entrySet())if(!entry.getValue().equals(shown.get(entry.getKey())))changes.put(entry.getKey(),true);
        shown.clear();shown.putAll(pending);return changes;
    }
}
