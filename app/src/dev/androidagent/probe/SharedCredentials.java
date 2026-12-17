package dev.androidagent.probe;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import org.json.*;

/** The shared broker owns credentials. Only unauthenticated requests use the direct transport. */
final class SharedCredentials implements DeviceCapabilities.Backend, NetworkCapability.Transport {
    interface Remote {
        boolean connected();
        JSONObject call(DeviceCapabilities.Call call,String action,JSONObject data)throws Exception;
    }
    private final NetworkCapability.Transport device;
    private final Remote remote;
    SharedCredentials(NetworkCapability.Transport direct,Remote remote){
        this.device=direct;
        this.remote=remote;
    }
    public String id(){return "credentials";}
    public JSONObject describe(DeviceCapabilities.Call call)throws Exception{
        JSONObject empty=new JSONObject().put("type","object").put("properties",new JSONObject()).put("additionalProperties",false);
        return new JSONObject().put("status","ready").put("version",2)
            .put("description","List shared API metadata and the Calendar connection shared across all workspaces. Use network.http/request with the listed name. For registration direct the user to /credential. Never ask for raw tokens.")
            .put("operations",new JSONArray().put(new JSONObject().put("name","list").put("inputSchema",empty)));
    }
    public JSONObject execute(DeviceCapabilities.Call call,String op,JSONObject args)throws Exception{
        if(!op.equals("list")||args.length()!=0)throw new IOException("USE_SHARED_CREDENTIAL_SETTINGS");
        if(!remote.connected())throw new IOException("SHARED_LINK_REQUIRED");
        return remote.call(call,"credential_list",new JSONObject()).put("status","read");
    }
    public void validate(JSONObject args)throws Exception{
        String name=args.optString("credential","");
        if(name.isEmpty()){device.validate(args);return;}
        if(!remote.connected())throw new IOException("SHARED_LINK_REQUIRED");
        if(!name.startsWith("shared:"))name="shared:"+name;
        args.put("credential",name);
        String origin=CredentialVault.origin(args.getString("url"));
        if(name.equals("shared:google-calendar-personal")){
            if(!origin.equals("https://www.googleapis.com"))throw new IOException("CREDENTIAL_ORIGIN_MISMATCH");
            return;
        }
        JSONArray rows=remote.call(null,"credential_list",new JSONObject()).getJSONArray("credentials");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(!name.equals("shared:"+row.getString("name")))continue;
            if(!origin.equals(row.getString("origin")))throw new IOException("CREDENTIAL_ORIGIN_MISMATCH");
            return;
        }
        throw new IOException("CREDENTIAL_NOT_FOUND");
    }
    public JSONObject request(JSONObject args,BooleanSupplier cancelled)throws Exception{
        if(args.has("credential"))throw new IOException("CREDENTIAL_CONTEXT_REQUIRED");
        return device.request(args,cancelled);
    }
    public JSONObject request(DeviceCapabilities.Call call,JSONObject args)throws Exception{
        if(!args.has("credential"))return request(args,call.cancelled);
        if(call.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        return remote.call(call,"credential_request",new JSONObject(args.toString()));
    }
}
