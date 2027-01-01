package dev.androidagent.lab;

import io.github.muntashirakon.adb.LocalLink;
import java.io.*;

public class DisplayProtocolTest {
    private static byte[] message(String name,int id) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeUTF(name);
        out.writeInt(id);
        return buffer.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        ByteArrayOutputStream hello = new ByteArrayOutputStream();
        DisplayProtocol.announce(new DataOutputStream(hello),9);
        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        DataOutputStream response = new DataOutputStream(reply);
        int[] opened = {0};
        DisplayProtocol.receive(new DataInputStream(new ByteArrayInputStream(hello.toByteArray())),
                response,id-> { if (id!=9) throw new AssertionError(); opened[0]++; });
        if (opened[0]!=1 || !"LAUNCHED".equals(new DataInputStream(
                new ByteArrayInputStream(reply.toByteArray())).readUTF())) throw new AssertionError();
        reply.reset();
        for (byte[] bad : new byte[][]{new byte[0],message("DISPLAY_READY",0),
                message("DISPLAY_READY",-1),message("CHROME_CONFLICT",9),message("ignored secret",9),
                message("LAUNCHED",9),message("OWNER",9)}) {
            try {
                DisplayProtocol.receive(new DataInputStream(new ByteArrayInputStream(bad)),
                        response,id-> { throw new AssertionError("unexpected launch"); });
                throw new AssertionError();
            } catch (IOException expected) {
                if (reply.size()!=0 || String.valueOf(expected.getMessage()).contains("secret"))
                    throw new AssertionError();
            }
        }
        try {
            DisplayProtocol.receive(new DataInputStream(new ByteArrayInputStream(hello.toByteArray())),
                    response,id->{ throw new IOException("LAUNCH_DENIED"); });
            throw new AssertionError();
        } catch (IOException denied) {
            if (!"LAUNCH_DENIED".equals(denied.getMessage()) || reply.size()!=0) throw new AssertionError();
        }
        System.out.println("PASS one display launch, no default/negative target, no launch or ACK on EOF/conflict/denial");
    }
}
