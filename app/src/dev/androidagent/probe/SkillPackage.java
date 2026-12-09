package dev.androidagent.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Wire format: UTF-8 JSON content, hashed verbatim. No archives or executable installation. */
public final class SkillPackage {
    public static final int MAX_BYTES=262144, MAX_FILE_BYTES=131072, MAX_FILES=32;
    public static String hash(String content)throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
        StringBuilder out=new StringBuilder();for(byte b:digest)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
    public static void name(String value)throws IOException {
        if(!value.matches("[a-z0-9]+(?:-[a-z0-9]+)*")||value.length()>64)throw new IOException("INVALID_SKILL_NAME");
    }
    public static JSONObject validate(String content)throws Exception {
        if(content.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)throw new IOException("SKILL_PACKAGE_TOO_LARGE");
        JSONObject p=new JSONObject(content);
        Set<String> allowed=new HashSet<>(Arrays.asList("schemaVersion","name","description","tags","files","runtime","entrypoint","inputSchema","requiredCapabilities","sources","appVersionAssumptions"));
        for(Iterator<String> i=p.keys();i.hasNext();)if(!allowed.contains(i.next()))throw new IOException("INVALID_SKILL_FIELD");
        if(p.getInt("schemaVersion")!=1)throw new IOException("UNSUPPORTED_SKILL_SCHEMA");
        name(p.getString("name"));String description=p.getString("description");
        if(description.trim().isEmpty()||description.length()>512)throw new IOException("INVALID_SKILL_DESCRIPTION");
        JSONArray tags=p.getJSONArray("tags");if(tags.length()>32)throw new IOException("INVALID_SKILL_TAGS");
        for(int i=0;i<tags.length();i++)if(tags.getString(i).length()>64)throw new IOException("INVALID_SKILL_TAGS");
        JSONObject files=p.getJSONObject("files");if(files.length()>MAX_FILES||files.length()==0||files.getString("SKILL.md").trim().isEmpty())throw new IOException("INVALID_SKILL_FILES");
        for(Iterator<String> i=files.keys();i.hasNext();){String path=i.next();
            if(path.length()>180||!path.matches("[A-Za-z0-9_-]+(?:[./][A-Za-z0-9_-]+)*")||path.contains("..")||path.startsWith("/"))throw new IOException("INVALID_SKILL_PATH");
            String text=files.getString(path);if(text.indexOf('\0')>=0||text.getBytes(StandardCharsets.UTF_8).length>MAX_FILE_BYTES)throw new IOException("INVALID_SKILL_FILE");
            for(int j=0;j<text.length();j++){char ch=text.charAt(j);if(Character.isHighSurrogate(ch)){if(++j>=text.length()||!Character.isLowSurrogate(text.charAt(j)))throw new IOException("INVALID_SKILL_TEXT");}else if(Character.isLowSurrogate(ch))throw new IOException("INVALID_SKILL_TEXT");}
        }
        if(p.has("entrypoint")&&(!files.has(p.getString("entrypoint"))||p.optString("runtime").isEmpty()||p.optJSONObject("inputSchema")==null))throw new IOException("INVALID_SKILL_ENTRYPOINT");
        if(p.has("requiredCapabilities")){JSONArray caps=p.getJSONArray("requiredCapabilities");if(caps.length()>32)throw new IOException("INVALID_SKILL_CAPABILITIES");for(int i=0;i<caps.length();i++){JSONObject c=caps.getJSONObject(i);c.getString("id");if(c.getInt("version")<0)throw new IOException("INVALID_SKILL_CAPABILITIES");}}
        return p;
    }
    public static JSONObject summary(JSONObject s)throws Exception {
        JSONObject p=validate(s.getString("content")),out=new JSONObject();
        for(String key:Arrays.asList("skillId","revision","packageHash","createdAt","updatedAt","origin","deleted"))if(s.has(key))out.put(key,s.get(key));
        JSONObject v=s.optJSONObject("verification");if(v!=null)out.put("verification",new JSONObject().put("level",v.optString("level",v.optString("verificationLevel","unverified"))).put("packageHash",v.optString("packageHash")));
        return out.put("scope","workspace").put("name",p.getString("name")).put("description",p.getString("description")).put("tags",p.getJSONArray("tags")).put("runtime",p.optString("runtime","instructions")).put("requiredCapabilities",p.optJSONArray("requiredCapabilities")).put("modified",s.has("origin")&&!s.getJSONObject("origin").optString("packageHash").equals(s.getString("packageHash")));
    }
}
