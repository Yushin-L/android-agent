package dev.androidagent.probe;
import org.json.*;
import java.util.*;

/** Bounded display projection only. Never persists tool payloads or local image paths. */
public final class WidgetMessages {
    public static JSONArray project(JSONArray items)throws Exception{
        List<JSONObject> rows=new ArrayList<>();int budget=48000;boolean truncated=false;
        for(int i=items.length()-1;i>=0;i--){
            JSONObject item=items.getJSONObject(i);String type=item.optString("type"),role,text="";
            if(type.equals("agentMessage")){role="Android Agent";text=item.optString("text");}
            else if(type.equals("userMessage")){
                role="나";JSONArray content=item.optJSONArray("content");StringBuilder out=new StringBuilder();
                if(content!=null)for(int n=0;n<content.length();n++){JSONObject part=content.getJSONObject(n);
                    if(part.optString("type").equals("text")){String value=part.optString("text");String prefix="Attached workspace file: ";if(value.startsWith(prefix)){String path=value.substring(prefix.length()).replace('\\','/');value="첨부 · "+path.substring(path.lastIndexOf('/')+1);}out.append(value).append('\n');}
                    // Image entries duplicate the preceding attachment marker; no absolute path is exposed.
                }text=out.toString().trim();
            }else continue;
            if(text.isEmpty())continue;
            if(rows.size()>=80||budget<=0){truncated=true;break;}
            int keep=Math.min(text.length(),Math.min(budget,(80-rows.size())*1000));
            if(keep<text.length()){truncated=true;text=text.substring(0,keep)+"\n[긴 메시지 · 앱에서 확인]";}
            budget-=text.length();List<JSONObject> chunks=new ArrayList<>();
            boolean markdown=type.equals("agentMessage");
            JSONArray blocks=markdown?WidgetMarkdown.blocks(text):new JSONArray().put(new JSONObject().put("kind","paragraph").put("text",text).put("spans",new JSONArray()));
            for(int bi=0;bi<blocks.length();bi++){
                JSONObject block=blocks.getJSONObject(bi);String value=block.getString("text");JSONArray styles=block.getJSONArray("spans");
                if(block.optString("kind").equals("table")){
                    JSONArray table=block.getJSONArray("cells"),headers=table.optJSONArray(0);
                    // Keep one header and a few data rows together; never style individual rows differently.
                    JSONArray group=new JSONArray();StringBuilder plain=new StringBuilder();int groupStart=1;
                    for(int ri=1;ri<table.length();ri++){
                        JSONArray cells=table.getJSONArray(ri);StringBuilder card=new StringBuilder();
                        for(int ci=0;ci<cells.length();ci++){if(ci>0)card.append('\n');if(headers!=null&&ci<headers.length())card.append(headers.getJSONObject(ci).getString("text")).append(": ");card.append(cells.getJSONObject(ci).getString("text"));}
                        if(group.length()>0&&(group.length()>=6||plain.length()+card.length()>1800)){
                            tableGroup(chunks,group,headers,plain.toString(),groupStart,role,item,bi);group=new JSONArray();plain.setLength(0);groupStart=ri;
                        }
                        if(plain.length()>0)plain.append("\n\n");plain.append(card);group.put(cells);
                    }
                    if(group.length()>0||table.length()==1)tableGroup(chunks,group,headers,plain.length()==0?value:plain.toString(),groupStart,role,item,bi);
                }else split(chunks,block,value,styles,role,item,bi,markdown);
            }
            Collections.reverse(chunks);rows.addAll(chunks);
        }
        Collections.reverse(rows);JSONArray result=new JSONArray();
        if(truncated)result.put(new JSONObject().put("role","표시 범위").put("text","최근 대화 일부입니다. 이전 기록과 긴 메시지는 앱에서 확인하세요."));
        // Apply post-expansion budgets from newest to oldest; JSON also bounds style/cell inflation.
        List<JSONObject> bounded=new ArrayList<>();int bytes=0,spans=0,cells=0;
        for(int i=rows.size()-1;i>=0;i--){JSONObject row=rows.get(i);int size=row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;int count=row.optJSONArray("spans")==null?0:row.getJSONArray("spans").length();int cellCount=0;JSONArray tableRows=row.optJSONArray("tableRows");if(tableRows!=null){for(int ri=0;ri<tableRows.length();ri++){JSONArray tableCells=tableRows.getJSONArray(ri);cellCount+=WidgetTable.expandedCells(tableCells.length());for(int ci=0;ci<tableCells.length();ci++)count+=tableCells.getJSONObject(ci).getJSONArray("spans").length()*(ci==0?Math.max(1,tableCells.length()-1):1);}}
            if(bounded.size()>=80||bytes+size>240000||spans+count>2500||cells+cellCount>240){truncated=true;break;}bytes+=size;spans+=count;cells+=cellCount;bounded.add(row);}
        Collections.reverse(bounded);if(truncated&&result.length()==0)result.put(new JSONObject().put("role","표시 범위").put("text","최근 대화 일부입니다. 긴 원문은 앱에서 확인하세요."));
        for(JSONObject row:bounded)result.put(row);return result;
    }
    private static void tableGroup(List<JSONObject> out,JSONArray rows,JSONArray headers,String text,int rowStart,String role,JSONObject item,int bi)throws Exception{
        JSONArray all=new JSONArray();if(headers!=null)all.put(headers);for(int i=0;i<rows.length();i++)all.put(rows.get(i));
        out.add(new JSONObject().put("kind","table").put("tableRows",all).put("columns",headers==null?0:headers.length()).put("rowStart",rowStart).put("continued",rowStart>1).put("text",text).put("spans",new JSONArray()).put("markdownRendered",true).put("role",role).put("message",item.optString("id")).put("block",bi));
    }
    private static void split(List<JSONObject> out,JSONObject block,String value,JSONArray spans,String role,JSONObject item,int bi,boolean markdown)throws Exception{
        for(int start=0;start<value.length();){int end=Math.min(start+1000,value.length());
            if(block.optString("kind").equals("code")){int line=start;for(int n=0;n<12;n++){line=value.indexOf('\n',line);if(line<0)break;line++;if(n==11)end=Math.min(end,line);}}
            if(end<value.length()&&block.optString("kind").equals("code")){int newline=value.lastIndexOf('\n',end-1);if(newline>start)end=newline+1;}
            if(end<value.length()&&Character.isHighSurrogate(value.charAt(end-1)))end--;
            JSONObject row=new JSONObject(block.toString());row.remove("cells");
            out.add(row.put("role",role+(start==0?"":" · 계속")).put("text",value.substring(start,end)).put("spans",WidgetMarkdown.slice(spans,start,end)).put("markdownRendered",markdown).put("message",item.optString("id")).put("block",bi).put("continued",start>0));start=end;
        }
    }
}
