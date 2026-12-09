package dev.androidagent.probe;
import org.json.JSONObject;
public class RemotePairProofTest {
 public static void main(String[] args)throws Exception{
  JSONObject pair=new JSONObject().put("web","cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc");
  String id="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",binding="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA / BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";
  String proof=RemotePairStore.proof(pair,"web",id,binding);
  if(!proof.equals("6469873fc3440ac92ce9233f1dae5bc053f4c498a54524d4d39ea919d87ef4cd"))throw new AssertionError("cross-language HMAC vector");
  if(proof.equals(RemotePairStore.proof(pair,"phone",id,binding)))throw new AssertionError("role binding");
  if(proof.equals(RemotePairStore.proof(pair,"web",id,binding+"0")))throw new AssertionError("certificate binding");
  if(proof.equals(RemotePairStore.proof(pair,"web",id+"0",binding)))throw new AssertionError("connection binding");
  System.out.println("PASS native reconnect HMAC vector, roles, certificate and connection binding");
 }
}
