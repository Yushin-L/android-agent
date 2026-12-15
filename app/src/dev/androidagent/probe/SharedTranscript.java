package dev.androidagent.probe;

import java.util.LinkedHashMap;
import java.util.Map;
import org.json.*;

/** Build the conversation view from shared turns and local messages or file results. */
final class SharedTranscript {
    private final LinkedHashMap<String,JSONObject> turns=new LinkedHashMap<>();
    long boundary;
    JSONObject latest;

    boolean update(JSONArray page)throws JSONException{
        boolean changed=false;
        for(int i=0;i<page.length();i++){
            JSONObject row=page.getJSONObject(i);
            String id=row.getString("id");
            JSONObject previous=turns.get(id);
            if(previous!=null&&previous.getInt("rev")==row.getInt("rev"))continue;
            turns.put(id,row);
            if(row.getLong("seq")>=boundary){boundary=row.getLong("seq");latest=row;}
            changed=true;
        }
        return changed;
    }
    static boolean active(JSONObject row){
        if(row==null)return false;
        switch(row.optString("state")){
            case "running":case "queued":case "approval":case "phone_request":case "notified":case "unknown":return true;
            default:return false;
        }
    }
    static String state(JSONObject row){
        switch(row.optString("state")){
            case "running":return "응답 작성 중";
            case "queued":return "접수됨";
            case "approval":case "phone_request":case "notified":return "휴대폰 확인 대기";
            case "unknown":case "unresolved":return "실행 결과 확인 필요";
            case "failed":return "실행 실패";
            case "cancelled":return "중단됨";
            case "expired":return "만료됨";
            case "record":return "가져온 기록";
            default:return "완료";
        }
    }
    private static String marker(JSONObject user){
        JSONArray content=user.optJSONArray("content");
        if(content==null||content.length()<2||content.optJSONObject(0)==null)return "";
        String first=content.optJSONObject(0).optString("text");
        return first.matches("Shared turn ID: [0-9a-f-]{36}")?first.substring(16):"";
    }
    private static JSONObject message(String id,String prompt)throws JSONException{
        return new JSONObject().put("id",id).put("type","userMessage").put("content",new JSONArray().put(new JSONObject().put("type","text").put("text",prompt)));
    }
    private static void addLocalItem(JSONArray out,JSONObject item)throws JSONException{
        switch(item.optString("type")){
            case "userMessage":case "agentMessage":
                out.put(item);break;
            case "imageGeneration":
                JSONObject image=item.optJSONObject("workspaceFile");
                if(image!=null&&image.has("path"))out.put(new JSONObject().put("type","localFile").put("file",image));
                else if(!item.optString("fileError").isEmpty())out.put(new JSONObject().put("type","fileError").put("text",item.optString("fileError")));
                break;
            case "dynamicToolCall":
                JSONArray results=item.optJSONArray("contentItems");
                if(!item.optBoolean("success")||results==null)break;
                for(int i=0;i<results.length();i++){
                    JSONObject entry=results.optJSONObject(i);
                    if(entry==null)continue;
                    JSONObject file;
                    try{file=new JSONObject(entry.optString("text"));}catch(JSONException unrelated){continue;}
                    if(file.has("path")&&file.has("size")&&!file.optBoolean("directory"))
                        out.put(new JSONObject().put("type","localFile").put("file",file));
                }
                break;
        }
    }
    static JSONArray steps(JSONArray items,JSONArray baseline)throws JSONException{
        return steps(items,baseline,null);
    }
    private static final java.util.regex.Pattern PRIVATE_COMMAND=java.util.regex.Pattern.compile(
        "(?i)fh-env|bearer|password|secret|token|api[_-]?key|authorization|cookie|passwd|private key|github_pat_|gh[pousr]_|sk-|AIza|://[^/\\s]+@|(?:^|\\s)(?:-u|--user|--header|-H)\\s");
    static JSONArray steps(JSONArray items,JSONArray baseline,JSONArray log)throws JSONException{
        java.util.Set<String> previous=new java.util.HashSet<>();
        for(int i=0;i<baseline.length();i++)previous.add(baseline.getString(i));
        JSONArray out=new JSONArray();int offset=0,messages=0,budget=64000;
        for(int i=0;i<items.length()&&out.length()<512;i++){
            JSONObject item=items.getJSONObject(i);
            if(previous.contains(item.optString("id")))continue;
            String type=item.optString("type"),label,result="",state=item.optString("status","");int created=0;
            JSONObject detail=new JSONObject();
            for(String key:new String[]{"startedMs","endedMs"})if(!item.isNull(key))detail.put(key,item.getLong(key));
            switch(type){
                case "modelCall":case "modelRetry":
                    if(log!=null&&log.length()<1024){
                        detail.put("kind",type).put("state",state);
                        for(String key:new String[]{"model","inputTokens","outputTokens","attempt","httpStatus","waitMs"})
                            if(!item.isNull(key))detail.put(key,item.get(key));
                        log.put(detail);
                    }
                    continue;
                case "agentMessage":
                    String text=item.optString("text");offset+=text.codePointCount(0,text.length())+(messages++>0?2:0);continue;
                case "commandExecution":
                    label="명령 실행";result=item.optString("aggregatedOutput","");
                    if(!item.isNull("exitCode"))detail.put("exitCode",item.optInt("exitCode"));
                    String command=item.optString("command","");
                    if(PRIVATE_COMMAND.matcher(command).find()){
                        detail.put("private",true);result="인증정보 보호를 위해 출력을 숨겼습니다.";
                    }else if(command.length()<=4096&&command.length()<=budget){
                        detail.put("command",command);budget-=command.length();
                    }else detail.put("limited",true);
                    if(!item.isNull("exitCode"))result="종료 코드 "+item.optInt("exitCode")+(result.isEmpty()?"":"\n"+result);break;
                case "fileChange":
                    label="파일 변경";JSONArray changes=item.optJSONArray("changes");StringBuilder paths=new StringBuilder();
                    for(int j=0;changes!=null&&j<changes.length();j++){
                        JSONObject change=changes.getJSONObject(j),kind=change.optJSONObject("kind");
                        if(kind!=null&&"add".equals(kind.optString("type"))&&"completed".equals(state))created++;
                        if(paths.length()<2048)paths.append(change.optString("path")).append('\n');
                    }
                    result=paths.toString().trim();break;
                case "dynamicToolCall":case "mcpToolCall":
                    label=item.optString("tool","도구 호출");if(!item.isNull("success"))state=item.optBoolean("success")?"completed":"failed";
                    JSONObject r=item.optJSONObject("result");JSONArray content=r==null?item.optJSONArray("contentItems"):r.optJSONArray("content");
                    if("dynamicToolCall".equals(type) && "device_execute".equals(label) && content!=null && content.length()==2){
                        JSONObject extra=content.optJSONObject(1);
                        if(extra!=null){
                            JSONArray calls=null;
                            try{calls=new JSONObject(extra.optString("text")).optJSONArray("credentialActivity");}
                            catch(JSONException ignored){ /* Older tool response. */ }
                            if(calls!=null && calls.length()>0){
                                CredentialActivity.appendSteps(calls,out,offset);
                                continue;
                            }
                        }
                    }
                    if("dynamicToolCall".equals(type) && "device_execute".equals(label) && "inProgress".equals(state)){
                        JSONObject call=item.optJSONObject("arguments");
                        JSONObject args=call==null?null:call.optJSONObject("arguments");
                        if(args!=null && CredentialActivity.matches(call.optString("capability"),call.optString("operation"),args)){
                            JSONObject step=CredentialActivity.describe(args,null).put("state",state);
                            CredentialActivity.appendSteps(new JSONArray().put(step),out,offset);
                            continue;
                        }
                    }
                    if(!label.toLowerCase(java.util.Locale.ROOT).matches(".*(credential|secret|token|auth).*")){
                        StringBuilder output=new StringBuilder();
                        for(int j=0;content!=null&&j<content.length()&&output.length()<2048;j++){
                            JSONObject part=content.optJSONObject(j);
                            if(part!=null&&part.has("text"))output.append(part.optString("text")).append('\n');
                        }
                        result=output.toString().trim();
                    }
                    break;
                case "webSearch":label="웹 검색";result=item.optString("query");break;
                case "imageGeneration":label="이미지 생성";break;
                default:continue;
            }
            result=result.replaceAll("(?i)\\bbearer\\s+[^\\s\",}]+","Bearer [숨김]");
            result=result.replaceAll("(?i)(bearer\\s+|(?:api[_-]?key|access[_-]?token|authorization|client_secret|password)[\"\\s:=]+)[^\\s\",}]+","$1[숨김]");
            if(result.length()>2048){
                int end=2040;if(Character.isHighSurrogate(result.charAt(end-1)))end--;
                result=result.substring(0,end)+"\n… (일부)";
            }
            if(log!=null&&log.length()<1024)log.put(detail.put("index",out.length()));
            out.put(new JSONObject().put("at",offset).put("label",label.substring(0,Math.min(96,label.length())))
                .put("state",state).put("result",result).put("created",created));
        }
        return out;
    }
    JSONArray items(JSONArray local)throws JSONException{
        JSONArray out=new JSONArray(),group=out;
        Map<String,JSONArray> groups=new LinkedHashMap<>();
        for(int i=0;i<local.length();i++){
            JSONObject item=local.getJSONObject(i);
            if("userMessage".equals(item.optString("type"))){
                String id=marker(item);
                if(!id.isEmpty()){
                    group=new JSONArray();groups.put(id,group);
                    JSONArray content=item.getJSONArray("content");
                    String text=content.getJSONObject(content.length()-1).optString("text");
                    int guide=text.lastIndexOf("\nFor files you create for the user using shell or scripts,");
                    if(guide>=0)text=text.substring(0,guide);
                    group.put(message("local-"+id,text));continue;
                }
            }
            addLocalItem(group,item);
        }
        for(JSONObject row:turns.values()){
            String id=row.getString("id"),prompt=row.optString("prompt"),answer=row.optString("answer");
            JSONArray nativeItems=groups.remove(id);
            if(row==latest){
                String status=row.optString("state"),intent=row.optString("intentState");
                boolean review=active(row)&&!row.optBoolean("stop")&&("requested".equals(intent)||"notified".equals(intent));
                if(review||"unknown".equals(status)||"notified".equals(status)||"phone_request".equals(status)
                        ||"failed".equals(status)||"expired".equals(status)||"cancelled".equals(status)||"unresolved".equals(status)){
                    JSONObject control=new JSONObject(row,new String[]{"chat","id","state"});
                    if(review)control.put("intentState",intent).put("intentRequest",row.optString("intentRequest"));
                    out.put(new JSONObject().put("type","sharedStatus").put("turn",control).put("text",review?"휴대폰에서 앱 실행 승인 대기":state(row)));
                }
            }
            JSONArray files=row.optJSONArray("files");
            if(files!=null)for(int j=0;j<files.length();j++)out.put(new JSONObject().put("type","sharedFile").put("file",files.getJSONObject(j)));
            if(!prompt.isEmpty())out.put(message(id+"-user",prompt));
            JSONArray blocks=row.optJSONArray("blocks");
            if(blocks!=null&&blocks.length()>0){
                for(int j=0;j<blocks.length();j++){
                    JSONObject block=blocks.getJSONObject(j);String key=id+"-block-"+j;
                    if(block.has("steps"))out.put(new JSONObject().put("type","toolGroup").put("id",key).put("block",block));
                    else out.put(new JSONObject().put("type","agentMessage").put("id",key).put("text",block.getString("text")));
                }
                continue;
            }
            boolean localAnswer=false;
            if(nativeItems!=null)for(int j=1;j<nativeItems.length();j++){
                JSONObject item=nativeItems.getJSONObject(j);
                if("localFile".equals(item.optString("type")))continue;
                out.put(item);
                localAnswer|="agentMessage".equals(item.optString("type"));
            }
            if(!localAnswer&&!answer.isEmpty())out.put(new JSONObject().put("type","agentMessage").put("id",id+"-agent").put("text",answer));

        }
        for(JSONArray pending:groups.values())for(int j=0;j<pending.length();j++)out.put(pending.get(j));
        return out;
    }
}
