package dev.androidagent.probe;

import java.io.IOException;
import org.json.*;
import org.mozilla.javascript.*;

/** Interpreter, JSON-only host boundary. Not a separate process or a memory sandbox. */
public final class ScriptRuntime {
    public interface Host { JSONObject invoke(String capability,String operation,JSONObject arguments,int index)throws Exception; }
    public static final class Failure extends IOException {
        public final int line;public final String diagnostic;
        Failure(RhinoException e){super("SCRIPT_EXECUTION_FAILED");line=Math.max(1,e.lineNumber()-1);String detail=e.details();diagnostic=detail==null?"JavaScript error":detail.substring(0,Math.min(512,detail.length()));}
    }
    private static final class Stop extends Error { Stop(String code){super(code);} }
    public static final class Result {
        public final JSONObject value; public final int assertions,calls;
        Result(JSONObject value,int assertions,int calls){this.value=value;this.assertions=assertions;this.calls=calls;}
    }
    public Result run(String code,JSONObject input,Host host,java.util.function.BooleanSupplier cancelled)throws Exception{
        if(code.length()>65536||input.toString().length()>65536)throw new IOException("SCRIPT_SIZE_LIMIT");
        final long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        final int[] counts={0,0,0};final boolean[] failed={false};
        Runnable check=()->{if(cancelled.getAsBoolean())throw new Stop("CANCELLED");if(System.nanoTime()>deadline)throw new Stop("SCRIPT_TIME_LIMIT");};
        ContextFactory factory=new ContextFactory(){
            protected Context makeContext(){Context c=super.makeContext();c.setOptimizationLevel(-1);c.setLanguageVersion(Context.VERSION_ES6);c.setInstructionObserverThreshold(10000);c.setMaximumInterpreterStackDepth(128);c.setClassShutter(name->false);return c;}
            protected void observeInstructionCount(Context c,int n){check.run();counts[2]+=n;if(counts[2]>2000000)throw new Stop("SCRIPT_INSTRUCTION_LIMIT");}
        };
        try{return factory.call(cx->{
            check.run();ScriptableObject scope=cx.initSafeStandardObjects();
            BaseFunction bridge=new BaseFunction(){public Object call(Context c,Scriptable s,Scriptable self,Object[] a){
                check.run();if(++counts[0]>32)throw new Stop("SCRIPT_CALL_LIMIT");
                try{
                    if(a.length!=3||!(a[0] instanceof CharSequence)||!(a[1] instanceof CharSequence)||!(a[2] instanceof CharSequence))throw new IOException("SCRIPT_CALL_ARGUMENTS");
                    String cap=a[0].toString();if(cap.equals("agent.code"))throw new IOException("SCRIPT_RECURSION_DENIED");
                    if(cap.equals("credentials")&&a[1].toString().equals("store"))throw new IOException("CREDENTIAL_STORE_DIRECT_CALL_REQUIRED");
                    JSONObject result=host.invoke(cap,a[1].toString(),new JSONObject(a[2].toString()),counts[0]);
                    String status=result.optString("status");
                    if(!java.util.Arrays.asList("read","ready","verified_local","conflict","already_installed","not_found","not_connected","prepared","approval_required","user_action_required","dispatched","completed","policy_denied","policy_changed","cancelled","expired","outcome_unknown","unknown_outcome","dispatch_failed","handler_unavailable_or_not_visible","android_permission_denied").contains(status))throw new IOException("SCRIPT_HOST_STATUS_UNSUPPORTED");
                    String json=result.toString();if(json.length()>262144)throw new IOException("SCRIPT_OUTPUT_LIMIT");check.run();return json;
                }catch(Exception e){failed[0]=true;String message=e.getMessage();throw hostError(message!=null&&message.matches("[A-Z_0-9]+")?message:"SCRIPT_HOST_FAILED");}
            }};
            BaseFunction assertion=new BaseFunction(){public Object call(Context c,Scriptable s,Scriptable self,Object[] a){check.run();if(a.length==0||!Context.toBoolean(a[0])){failed[0]=true;throw hostError("SCRIPT_ASSERTION_FAILED");}counts[1]++;return Undefined.instance;}};
            ScriptableObject.putProperty(scope,"__bridge",bridge);ScriptableObject.putProperty(scope,"__assert",assertion);
            ScriptableObject.putProperty(scope,"__input",input.toString());
            String wrapper="(function(bridge,assertion,inputJSON){'use strict';var input=JSON.parse(inputJSON);var device=Object.freeze({call:function(c,o,a){return JSON.parse(bridge(c,o,JSON.stringify(a||{})));},discover:function(c){return JSON.parse(bridge(c||'', '$discover','{}'));}});var assert=function(ok){assertion(ok);};return JSON.stringify((function(input,device,assert){'use strict';\n";
            // No host Java objects, Java package globals, filesystem, networking or async callbacks.
            Object output=cx.evaluateString(scope,wrapper+code+"\n})(input,device,assert));})(__bridge,__assert,__input)","agent-script",1,null);
            check.run();if(failed[0])throw new Stop("SCRIPT_FAILED");
            String json=Context.toString(output);if(json.length()>65536)throw new Stop("SCRIPT_OUTPUT_LIMIT");
            try{return new Result(new JSONObject(json),counts[1],counts[0]);}catch(JSONException e){throw new Stop("SCRIPT_RETURN_OBJECT_REQUIRED");}
        });}catch(Stop e){throw new IOException(e.getMessage());}catch(RhinoException e){throw new Failure(e);}catch(StackOverflowError e){throw new IOException("SCRIPT_STACK_LIMIT");}
    }
    private static RuntimeException hostError(String code){return Context.reportRuntimeError(code);}
}
