import dev.androidagent.probe.*;
import java.nio.file.*;
import org.json.*;

public class EntryWorkspaceTest {
    static void check(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("entry-workspace-");
        try{
            Path file=root.resolve("state.json");WorkspaceStore store=new WorkspaceStore(file);
            JSONObject first=EntryWorkspace.resolve(store,"");String a=first.getString("id");
            check(first.getString("activeSession").isEmpty());
            check(EntryWorkspace.resolve(store,"deleted").getString("id").equals(a));
            check(store.list().length()==1);
            String b=store.create("업무");store.attach(b,"old");store.saveUi(b,"old","초안",120);store.attach(b,"new");
            JSONObject chosen=EntryWorkspace.resolve(new WorkspaceStore(file),b);
            check(chosen.getString("id").equals(b));check(chosen.getString("activeSession").equals("new"));
            check(chosen.getJSONArray("sessions").getJSONObject(0).getString("draft").equals("초안"));
            store.select(b,"old");check(EntryWorkspace.resolve(store,b).getString("activeSession").equals("old"));
            store.delete(b);check(EntryWorkspace.resolve(store,b).getString("id").equals(a));
            store.delete(a);EntryWorkspace.resolve(store,a);check(store.list().length()==1);
            System.out.println("PASS EntryWorkspace: cold/repeated floating entry, deleted workspace, active session and draft preservation; no model calls");
        }finally{try(java.util.stream.Stream<Path> paths=Files.walk(root)){paths.sorted(java.util.Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(Exception e){throw new RuntimeException(e);}});}}
    }
}
