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
        lease.consume(first,11,true);
        reject(()->lease.consume(first,12,true));
        int next = lease.observed(20);
        reject(()->lease.consume(next,60020,true));
        int changed = lease.observed(70);
        reject(()->lease.consume(changed,71,false));
        reject(()->lease.consume(changed,72,true));
        lease.observed(80);
        reject(()->lease.consume(changed,81,true));
        System.out.println("PASS Chrome step schemas, bounds, stale/replayed/changed frames");
    }
}
