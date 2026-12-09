package dev.androidagent.probe;

import java.io.IOException;
import org.json.*;

/** Explicit remote operations. A downloaded package is never executed here. */
public final class SkillsRepository implements DeviceCapabilities.Backend {
    public interface Gateway {JSONObject post(String operation,JSONObject body)throws Exception;boolean connected();}
    private final SkillStore local;private final Gateway remote;
    public SkillsRepository(SkillStore local,Gateway remote){this.local=local;this.remote=remote;}
    public String id(){return "skills.repository";}
    private static JSONObject f(String type)throws Exception{return SkillStore.field(type);}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception {
        JSONObject named=new JSONObject().put("skillId",f("string")),version=new JSONObject(named.toString()).put("revision",f("integer"));
        JSONObject mutation=new JSONObject(named.toString()).put("expectedRevision",f("integer")).put("requestId",f("string")).put("repositoryId",f("string"));
        return new JSONObject().put("status",remote.connected()?"ready":"not_connected").put("version",1).put("scope","repository")
          .put("instructions","Private repository; uses the existing feedback server connection in settings; no separate skill login or code. Search -> inspect exact revision/hash -> download into current GUI -> agent.skills/read -> agent.code/run_skill. No auto sync or auto execution. Upload only reusable files authorized for sharing, never local receipts or conversation. Each mutation requires a stable requestId (8-128 ASCII letters/digits/_/-); reuse identical arguments after response loss or query receipt. Check status for repositoryId. Remote verification is not local evidence.")
          .put("operations",new JSONArray()
            .put(SkillStore.op("status","Connection and repository identity.",new JSONObject()))
            .put(SkillStore.op("search","Indexed Korean/English substring search; stable skillId order, cursor is last ID.",new JSONObject().put("query",f("string")).put("cursor",f("string")).put("limit",f("integer")).put("includeDeleted",f("boolean"))))
            .put(SkillStore.op("inspect","Read a remote package snapshot, not executable.",version,"skillId","revision"))
            .put(SkillStore.op("versions","Read remote version history.",named,"skillId"))
            .put(SkillStore.op("download","Install an exact snapshot. Conflict unless expectedLocalRevision matches; optional localName.",new JSONObject(version.toString()).put("packageHash",f("string")).put("repositoryId",f("string")).put("localName",f("string")).put("expectedLocalRevision",f("integer")),"skillId","revision","packageHash","repositoryId"))
            .put(SkillStore.op("upload","Publish exact local revision as new remote skill or new remote revision. skillId optional only for creation with expectedRevision=0.",new JSONObject(mutation.toString()).put("localName",f("string")).put("localRevision",f("integer")),"localName","localRevision","expectedRevision","requestId","repositoryId"))
            .put(SkillStore.op("remove","Tombstone remote item only.",mutation,"skillId","expectedRevision","requestId","repositoryId"))
            .put(SkillStore.op("restore","Restore old remote revision as a new revision.",new JSONObject(mutation.toString()).put("revision",f("integer")),"skillId","revision","expectedRevision","requestId","repositoryId"))
            .put(SkillStore.op("receipt","Look up mutation outcome without sending it again.",new JSONObject().put("requestId",f("string")),"requestId")));
    }
    public JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject a)throws Exception {
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        if(op.equals("status")){SkillStore.keys(a);return remote.connected()?remote.post("status",a):new JSONObject().put("status","not_connected");}
        if(!remote.connected())throw new IOException("SKILLS_NOT_CONNECTED_OPEN_SETTINGS");
        JSONObject body=new JSONObject(a.toString());
        if(op.equals("download")){
            SkillStore.keys(a,"skillId","revision","packageHash","repositoryId","localName","expectedLocalRevision");
            if(a.getInt("revision")<1)throw new IOException("INVALID_SKILL_REVISION");
            JSONObject packageData=remote.post("inspect",new JSONObject().put("skillId",a.getString("skillId")).put("revision",a.getInt("revision")));
            if(!packageData.getString("repositoryId").equals(a.getString("repositoryId")))throw new IOException("REPOSITORY_CHANGED");
            if(packageData.optBoolean("deleted"))throw new IOException("SKILL_REMOVED");
            if(packageData.getInt("revision")!=a.getInt("revision")||!packageData.getString("skillId").equals(a.getString("skillId"))||!packageData.getString("packageHash").equals(a.getString("packageHash")))throw new IOException("SKILL_PACKAGE_CHANGED");
            JSONObject origin=new JSONObject().put("repositoryId",packageData.getString("repositoryId")).put("remoteSkillId",packageData.getString("skillId")).put("remoteRevision",packageData.getInt("revision")).put("packageHash",packageData.getString("packageHash"));
            if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
            return local.install(c.workspace,packageData.getString("content"),a.getString("packageHash"),origin,a.optString("localName"),a.optInt("expectedLocalRevision"));
        }
        if(op.equals("upload")){
            SkillStore.keys(a,"localName","localRevision","skillId","expectedRevision","requestId","repositoryId");
            if(a.getInt("localRevision")<1)throw new IOException("INVALID_SKILL_REVISION");
            JSONObject snapshot=local.snapshot(c.workspace,a.getString("localName"),a.getInt("localRevision"));
            body.remove("localName");body.remove("localRevision");body.put("content",snapshot.getString("content")).put("packageHash",snapshot.getString("packageHash"));
        }else if(op.equals("remove"))SkillStore.keys(a,"skillId","expectedRevision","requestId","repositoryId");
        else if(op.equals("restore"))SkillStore.keys(a,"skillId","expectedRevision","requestId","repositoryId","revision");
        else if(op.equals("search"))SkillStore.keys(a,"query","cursor","limit","includeDeleted");
        else if(op.equals("inspect"))SkillStore.keys(a,"skillId","revision");
        else if(op.equals("versions"))SkillStore.keys(a,"skillId");
        else if(op.equals("receipt"))SkillStore.keys(a,"requestId");
        else throw new IOException("SKILL_OPERATION_UNAVAILABLE");
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        JSONObject result=remote.post(op,body);
        if(op.equals("inspect")){SkillPackage.validate(result.getString("content"));if(!SkillPackage.hash(result.getString("content")).equals(result.getString("packageHash")))throw new IOException("SKILL_PACKAGE_CHANGED");}
        if(java.util.Arrays.asList("upload","remove","restore").contains(op)){
            if(!result.optString("requestId").equals(a.getString("requestId"))||!java.util.Arrays.asList("ready","conflict").contains(result.optString("status")))throw new IOException("SKILLS_OUTCOME_UNKNOWN");
            if(result.optString("status").equals("ready")&&(!result.optString("repositoryId").equals(a.getString("repositoryId"))||result.optInt("revision")!=a.getInt("expectedRevision")+1))throw new IOException("SKILLS_OUTCOME_UNKNOWN");
        }
        return result;
    }
}
