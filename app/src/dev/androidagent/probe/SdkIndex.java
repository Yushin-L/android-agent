package dev.androidagent.probe;

import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Only members present in the build's public SDK stubs, never implementation-only methods. */
public final class SdkIndex {
    private final JSONObject classes;
    public final int api;
    public SdkIndex(InputStream input)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;
        while((n=input.read(b))!=-1){out.write(b,0,n);if(out.size()>8000000)throw new IOException("SDK_INDEX_SIZE");}
        JSONObject index=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));api=index.getInt("api");classes=index.getJSONObject("classes");
    }
    public boolean contains(String name){return classes.has(name)&&allowed(name);}
    private static boolean allowed(String name){
        if(name.startsWith("android."))return true;
        return name.startsWith("java.")&&!name.startsWith("java.lang.reflect.")&&!name.startsWith("java.lang.invoke.")&&!name.startsWith("java.lang.ref.")&&!name.startsWith("java.util.concurrent.Executors")&&!name.startsWith("java.util.concurrent.ForkJoin")&&!name.startsWith("java.util.concurrent.ThreadPool")&&!java.util.Arrays.asList("java.lang.Class","java.lang.ClassLoader","java.lang.Runtime","java.lang.System","java.lang.Thread","java.lang.ThreadGroup","java.lang.Process","java.lang.ProcessBuilder").contains(name);
    }
    public void require(Class<?> type)throws IOException{if(!contains(type.getName())||!Modifier.isPublic(type.getModifiers()))throw new IOException("ANDROID_PUBLIC_CLASS_REQUIRED");}
    public boolean permits(Member member){
        if(!Modifier.isPublic(member.getModifiers())||!contains(member.getDeclaringClass().getName()))return false;
        String key;
        if(member instanceof Method){Method m=(Method)member;if(m.getName().equals("getClass")||m.getName().equals("wait")||m.getName().startsWith("notify"))return false;key="M "+m.getName()+" "+signature(m.getParameterTypes(),m.getReturnType());}
        else if(member instanceof Constructor){Constructor<?> c=(Constructor<?>)member;key="M <init> "+signature(c.getParameterTypes(),void.class);}
        else{Field f=(Field)member;key="F "+f.getName()+" "+descriptor(f.getType());}
        JSONArray list=classes.optJSONArray(member.getDeclaringClass().getName());if(list==null)return false;for(int i=0;i<list.length();i++)if(key.equals(list.optString(i)))return true;return false;
    }
    public static String signature(Class<?>[] parameters,Class<?> result){StringBuilder b=new StringBuilder("(");for(Class<?> p:parameters)b.append(descriptor(p));return b.append(')').append(descriptor(result)).toString();}
    private static String descriptor(Class<?> t){if(t.isArray())return t.getName().replace('.','/');if(!t.isPrimitive())return "L"+t.getName().replace('.','/')+";";if(t==void.class)return "V";if(t==boolean.class)return "Z";if(t==byte.class)return "B";if(t==short.class)return "S";if(t==int.class)return "I";if(t==long.class)return "J";if(t==float.class)return "F";if(t==double.class)return "D";return "C";}
}
