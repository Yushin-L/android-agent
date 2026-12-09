package dev.androidagent.probe;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Shared references resolve at the broker. Local secrets only enter the device HTTPS transport. */
final class SharedCredentials implements DeviceCapabilities.Backend, NetworkCapability.Transport {
    interface Remote {
        boolean connected();
        JSONObject call(String action, JSONObject data)throws Exception;
    }
    private final CredentialVault local;
    private final NetworkCapability.Transport device;
    private final Remote remote;
    SharedCredentials(CredentialVault local, NetworkCapability.Transport direct, Remote remote){
        this.local=local;
        this.device=local.transport(direct);
        this.remote=remote;
    }
    public String id(){return local.id();}
    public JSONObject describe(DeviceCapabilities.Call call)throws Exception{
        JSONObject info=local.describe(call);
        info.put("description", info.getString("description")+" List includes shared metadata when paired. Use shared:<name> for portable skills. Register shared secrets only in Settings.");
        return info;
    }
    public JSONObject execute(DeviceCapabilities.Call call,String op,JSONObject args)throws Exception{
        JSONObject result=local.execute(call,op,args);
        if(!op.equals("list")||!remote.connected())return result;
        JSONArray rows=result.getJSONArray("credentials");
        try{
            JSONArray shared=remote.call("credential_list",new JSONObject()).getJSONArray("credentials");
            for(int i=0;i<shared.length();i++){
                JSONObject row=shared.getJSONObject(i);
                rows.put(row.put("scope","shared").put("name","shared:"+row.getString("name")));
            }
        }catch(Exception unavailable){result.put("sharedStatus","unavailable");}
        return result;
    }
    public void validate(JSONObject args)throws Exception{
        String name=args.optString("credential","");
        if(name.isEmpty()){device.validate(args);return;}
        if(!name.startsWith("shared:")){
            try{device.validate(args);return;}catch(IOException missing){
                if(!"CREDENTIAL_NOT_FOUND".equals(missing.getMessage())||!remote.connected())throw missing;
            }
            args.put("credential","shared:"+name);
        }
        if(!remote.connected())throw new IOException("SHARED_LINK_REQUIRED");
        // Check the binding before recording a pending write. The broker checks it again when sending.
        JSONArray rows=remote.call("credential_list",new JSONObject()).getJSONArray("credentials");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(!args.getString("credential").equals("shared:"+row.getString("name")))continue;
            if(!CredentialVault.origin(args.getString("url")).equals(row.getString("origin")))throw new IOException("CREDENTIAL_ORIGIN_MISMATCH");
            return;
        }
        throw new IOException("CREDENTIAL_NOT_FOUND");
    }
    public JSONObject request(JSONObject args,BooleanSupplier cancelled)throws Exception{
        if(!args.optString("credential","").startsWith("shared:"))return device.request(args,cancelled);
        if(cancelled.getAsBoolean())throw new IOException("CANCELLED");
        return remote.call("credential_request",new JSONObject(args.toString()));
    }
}
