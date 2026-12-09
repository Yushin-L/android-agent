package dev.androidagent.probe;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.zip.*;

/** Extract the versioned interpreter library and host sources before starting the APK's native launcher. */
final class FreeHandRuntime {
    private FreeHandRuntime() {}

    static synchronized File install(Context context) throws Exception {
        String digest;
        try (BufferedReader reader=new BufferedReader(new InputStreamReader(
                context.getAssets().open("freehand-runtime.sha256"), StandardCharsets.US_ASCII))) {
            digest=reader.readLine();
        }
        if(digest==null||!digest.matches("[0-9a-f]{64}"))throw new IOException("FREEHAND_DIGEST");
        Path cache=context.getCodeCacheDir().toPath();
        Path target=cache.resolve("freehand-"+digest);
        if(Files.isDirectory(target))return target.toFile();
        Path stage=Files.createTempDirectory(cache,"freehand-install-");
        MessageDigest actual=MessageDigest.getInstance("SHA-256");
        try {
            Path archive=stage.resolve(".runtime.zip");
            try(InputStream input=context.getAssets().open("freehand-runtime.zip");
                java.security.DigestInputStream stream=new java.security.DigestInputStream(input,actual)){
                Files.copy(stream,archive);
            }
            StringBuilder hex=new StringBuilder();
            for(byte b:actual.digest())hex.append(String.format(java.util.Locale.ROOT,"%02x",b & 255));
            if(!digest.contentEquals(hex))throw new IOException("FREEHAND_PACKAGE_MISMATCH");
            try(ZipInputStream zip=new ZipInputStream(Files.newInputStream(archive))){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                    Path out=stage.resolve(entry.getName()).normalize();
                    if(!out.startsWith(stage)||out.equals(stage))throw new IOException("FREEHAND_PACKAGE_PATH");
                    Files.createDirectories(out.getParent());
                    Files.copy(zip,out);
                    out.toFile().setWritable(false,false);
                }
            }
            Files.delete(archive);
            Files.move(stage,target,StandardCopyOption.ATOMIC_MOVE);
            return target.toFile();
        } finally {
            if(Files.exists(stage)){
                try(java.util.stream.Stream<Path> files=Files.walk(stage)){
                    files.sorted(java.util.Comparator.reverseOrder()).forEach(p->p.toFile().delete());
                }
            }
        }
    }
}
