package dev.androidagent.lab;

import java.io.IOException;
import org.json.JSONObject;

public class StepTest {
    interface Test { void run() throws Exception; }
    static void reject(Test test) throws Exception {
        try { test.run(); throw new AssertionError(); } catch (IOException expected) {}
    }
    public static void main(String[] args) throws Exception {
        JSONObject tap = new JSONObject().put("x",719).put("y",1279).put("frame",1);
        new Step("tap",tap);
        Step enter = new Step("enter",new JSONObject().put("frame",5));
        if (enter.frame!=5 || !enter.label().contains("Enter")) throw new AssertionError();
        reject(()->new Step("enter",new JSONObject()));
        reject(()->new Step("enter",new JSONObject().put("frame",0)));
        reject(()->new Step("enter",new JSONObject().put("frame",5).put("key",3)));
        new Step("scroll",new JSONObject().put("frame",1).put("direction","up"));
        new Step("input",new JSONObject().put("frame",1).put("text","test 123"));
        reject(()->new Step("tap",tap.put("x",720)));
        reject(()->new Step("tap",tap.put("x",-1)));
        reject(()->new Step("tap",tap.put("x","1")));
        reject(()->new Step("tap",tap.put("x",0).put("display",0)));
        reject(()->new Step("observe",tap));
        reject(()->new Step("stop",tap));
        reject(()->new Step("shell",new JSONObject()));
        reject(()->new Step("input",new JSONObject().put("frame",1).put("text","test\n")));
        Step.Lease lease = new Step.Lease();
        reject(()->lease.consume(0,0,true));
        int first = lease.observed(10);
        if (lease.consume(first,11,true)!=Step.FrameResult.OK) throw new AssertionError();
        reject(()->lease.consume(first,12,true));
        int next = lease.observed(20);
        if (lease.consume(next,60020,true)!=Step.FrameResult.FRAME_EXPIRED) throw new AssertionError();
        reject(()->lease.consume(next,60021,true));
        int changed = lease.observed(70);
        if (lease.consume(changed,71,false)!=Step.FrameResult.FRAME_CHANGED) throw new AssertionError();
        reject(()->lease.consume(changed,72,true));
        int fresh = lease.observed(80);
        if (lease.consume(fresh,81,true)!=Step.FrameResult.OK) throw new AssertionError();
        lease.observed(82);
        reject(()->lease.consume(changed,81,true));
        for (Step.FrameResult status : Step.FrameResult.values()) {
            if (Step.FrameResult.decode(status.name(),true)!=status) throw new AssertionError();
            if (status!=Step.FrameResult.OK) reject(()->Step.FrameResult.decode(status.name(),false));
        }
        for (String status : new String[]{"STALE_FRAME","INPUT_UNCONFIRMED","OWNER","CHANNEL","secret"})
            reject(()->Step.FrameResult.decode(status,true));

        Step.Settle settle = new Step.Settle(100);
        if (settle.done(390,true) || settle.done(400,false) || settle.done(699,true)
                || !settle.done(700,true)) throw new AssertionError("settling");
        if (settle.done(1299,false) || !settle.done(1300,false)) throw new AssertionError("settling deadline");
        String steps = "TLS · DISPLAY_START · CHROME_FRAME · FRAME_CHANGED · STOP · DISPLAY_START";
        if (!Evidence.timeline(steps).equals("TLS\n\nDISPLAY_START · CHROME_FRAME · FRAME_CHANGED · STOP\n\nDISPLAY_START"))
            throw new AssertionError("session timeline");
        System.out.println("PASS Chrome step bounds, one-use frames, changed/expired refresh, settling and session timeline");
    }
}
