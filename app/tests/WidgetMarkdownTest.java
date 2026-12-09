import dev.androidagent.probe.*;
import org.json.*;
public class WidgetMarkdownTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 static boolean has(JSONObject r,String kind)throws Exception{JSONArray a=r.getJSONArray("spans");for(int i=0;i<a.length();i++)if(a.getJSONObject(i).getString("kind").equals(kind))return true;return false;}
 public static void main(String[] args)throws Exception{
  JSONObject r=WidgetMarkdown.render("# 제목\n\n**굵게** *기울임* ~~취소~~ `코드`\n\n3. 세 번째\n4. 네 번째\n\n| 항목 | 값 |\n|---|---|\n| A | B |\n\n```java\nint a = 1;\n```\n\n[링크](https://example.com)\n\n> 인용");
  String t=r.getString("text");check(t.contains("항목 | 값"));check(t.contains("A | B"));check(t.contains("3. 세 번째"));check(t.contains("int a = 1;"));check(t.contains("링크"));check(t.contains("인용"));for(String k:new String[]{"heading","bold","italic","strike","code"})check(has(r,k));check(!t.contains("~~")&&!t.contains("**")&&!t.contains("```"));
  StringBuilder longText=new StringBuilder("**");for(int i=0;i<1500;i++)longText.append('가');longText.append("**");JSONArray rows=WidgetMessages.project(new JSONArray().put(new JSONObject().put("type","agentMessage").put("text",longText.toString())));
  check(rows.length()==2);for(int i=0;i<rows.length();i++){JSONObject row=rows.getJSONObject(i);check(row.optBoolean("markdownRendered"));check(has(row,"bold"));check(!row.getString("text").contains("**"));JSONArray spans=row.getJSONArray("spans");for(int j=0;j<spans.length();j++){JSONObject s=spans.getJSONObject(j);check(s.getInt("start")>=0&&s.getInt("end")<=row.getString("text").length());}}
  r=WidgetMarkdown.render("```\nunfinished\ncode");check(has(r,"code"));check(r.getString("text").contains("unfinished"));
  r=WidgetMarkdown.render("<script>alert(1)</script>");check(r.getString("text").contains("<script>"));
  r=WidgetMarkdown.render("- [x] **완료**\n- [ ] 미완료\n  - [X] 하위 완료\n\n[x] 일반 문장\n\n`[x] 코드`\n\n```\n- [x] 원문\n```");t=r.getString("text");check(t.contains("☑ 완료")&&t.contains("☐ 미완료")&&t.contains("☑ 하위 완료"));check(t.contains("[x] 일반 문장")&&t.contains("[x] 코드")&&t.contains("- [x] 원문"));check(has(r,"bold"));
  System.out.println("PASS widget Markdown: headings/emphasis/strike/code, ordered lists, table content, quoted text, cross-row spans, incomplete streaming, literal HTML");
 }
}
