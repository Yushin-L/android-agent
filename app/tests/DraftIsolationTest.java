import dev.androidagent.probe.WorkspaceStore;
import java.nio.file.*;
public class DraftIsolationTest {
 static void check(boolean v){if(!v)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  Path root=Files.createTempDirectory("draft-isolation-");WorkspaceStore store=new WorkspaceStore(root.resolve("data.json"));
  try{
   String a=store.create("A"),b=store.create("B");store.attach(a,"a1");store.attach(b,"b1");store.saveUi(a,"a1","original",200);
   check(store.compareAndSaveUi(a,"a1","original","widget edit",200));
   check(!store.compareAndSaveUi(a,"a1","original","stale app edit",0));
   check(store.get(a).getJSONArray("sessions").getJSONObject(0).getString("draft").equals("widget edit"));
   check(store.compareAndSaveUi(b,"b1","","other widget",0));
   check(store.compareAndSaveUi(a,"a1","widget edit","",200));
   check(!store.compareAndSaveUi(a,"a1","widget edit","resurrect sent text",0));
   check(store.compareAndSaveUi(a,"a1","widget edit","",200));
   boolean rejected=false;try{store.compareAndSaveUi(b,"a1","","cross owner",0);}catch(java.io.IOException e){rejected=true;}check(rejected);
   check(new WorkspaceStore(root.resolve("data.json")).get(b).getJSONArray("sessions").getJSONObject(0).getString("draft").equals("other widget"));
   System.out.println("PASS draft compare-and-save: stale app/widget editors, sent-text resurrection, owner isolation and restart persistence");
  }finally{try(java.util.stream.Stream<Path> all=Files.walk(root)){all.sorted(java.util.Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(Exception e){throw new RuntimeException(e);}});}}
 }
}
