package dev.androidagent.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import java.io.IOException;
import org.json.JSONObject;

/** Native approval only. Neither the authorization URL nor the callback enters a WebView. */
final class WebAccountLink {
    private final AgentService service;
    private String pending="", pairing="";

    WebAccountLink(AgentService service){this.service=service;}

    void show(Activity host){
        JSONObject[] details=new JSONObject[2];
        service.submit(()->{
            details[0]=service.sharedPhone.connected();
            details[1]=SharedPhone.api(details[0],"phone_link_info",new JSONObject());
            service.refreshAccount();
        },error->{
            if(host.isFinishing()||host.isDestroyed())return;
            if(error!=null){notice("휴대폰 연결과 웹 서버 버전을 확인하세요.");return;}
            JSONObject config=details[0],info=details[1];
            String origin=config.optString("origin"),request=info.optString("request");
            AlertDialog.Builder dialog=new AlertDialog.Builder(host).setTitle("웹 계정 연결")
                .setNegativeButton("닫기",null);
            switch(info.optString("state")){
                case "linked":
                    dialog.setMessage(origin+"\n\n이 휴대폰으로 웹 계정을 연결했습니다. 연결을 해제해도 앱 로그인은 유지됩니다.")
                        .setPositiveButton("웹 연결 해제",(d,w)->disconnect(config));
                    break;
                case "requested":
                    if(!"ChatGPT 연결됨".equals(service.account)){
                        notice("먼저 이 휴대폰에서 ChatGPT에 로그인하세요.");return;
                    }
                    dialog.setMessage(origin+"\n\n확인 번호  "+info.optString("number")+
                        "\n\n직접 요청했고 웹에 표시된 번호가 같을 때만 승인하세요. 이 서버는 휴대폰이 꺼져 있어도 내 ChatGPT 요금제로 작업할 수 있습니다.")
                        .setPositiveButton("브라우저에서 승인",(d,w)->approve(host,config,request));
                    break;
                case "waiting":
                    dialog.setMessage("휴대폰 브라우저에서 승인을 마치세요. 다시 시작하려면 웹에서 연결을 취소하세요.");
                    break;
                default:
                    dialog.setMessage("웹의 설정 → 에이전트 계정에서 ‘휴대폰으로 로그인’을 누른 뒤 다시 열어 주세요.");
            }
            dialog.show();
        });
    }

    private void disconnect(JSONObject config){
        boolean[] revoked={false};
        service.submit(()->{
            verifyPairing(service.sharedPhone.catalogKey(config));
            revoked[0]=SharedPhone.api(config,"phone_link_disconnect",new JSONObject()).getBoolean("revoked");
        },error->notice(error!=null?"웹 계정 연결 해제 실패":revoked[0]?"웹 계정 연결을 해제했습니다.":
            "웹에서 로그아웃했습니다. 원격 권한 취소는 ChatGPT 설정에서 확인하세요."));
    }

    private JSONObject verifyPairing(String key)throws Exception{
        JSONObject current=service.sharedPhone.connected();
        if(!service.sharedPhone.catalogKey(current).equals(key))throw new IOException("PAIR_CHANGED");
        return current;
    }

    private void approve(Activity host,JSONObject config,String request){
        Uri[] authorize=new Uri[1];
        service.submit(()->{
            String key=service.sharedPhone.catalogKey(config);
            verifyPairing(key);
            JSONObject fields=service.linkRpc("listen",request);
            pending=request;pairing=key;
            JSONObject result=SharedPhone.api(config,"phone_link_start",fields.put("request",request));
            Uri url=Uri.parse(result.getString("url"));
            String redirect="http://127.0.0.1:"+fields.getInt("port")+"/auth/callback";
            if(!"https".equals(url.getScheme())||!"auth.openai.com".equals(url.getEncodedAuthority())
                ||!"/api/accounts/authorize".equals(url.getEncodedPath())||url.getFragment()!=null
                ||!request.equals(url.getQueryParameter("state"))||!redirect.equals(url.getQueryParameter("redirect_uri"))
                ||!fields.getString("client").equals(url.getQueryParameter("client_id"))
                ||!"S256".equals(url.getQueryParameter("code_challenge_method"))
                ||!"https://api.openai.com/v1".equals(url.getQueryParameter("resource")))
                throw new IOException("INVALID_AUTHORIZATION");
            authorize[0]=url;
        },error->{
            if(error==null&&!host.isDestroyed()&&!host.isFinishing()){
                try{host.startActivity(new Intent(Intent.ACTION_VIEW,authorize[0]));return;}
                catch(android.content.ActivityNotFoundException ignored){}
            }
            service.submit(()->{
                if(request.equals(pending)){clear();service.linkRpc("cancel",request);}
            },ignored->{});
            notice("웹에서 연결을 취소한 뒤 다시 요청하세요.");
        });
    }

    void complete(JSONObject params){
        service.submit(()->{
            if(pending.isEmpty()||!pending.equals(params.optString("request")))return;
            String key=pairing;
            clear();
            SharedPhone.api(verifyPairing(key),"phone_link_complete",params);
            notice(params.getJSONObject("callback").has("error")?"웹 계정 승인이 취소되었거나 만료되었습니다.":
                "웹 설정에서 계정 연결 결과를 확인하세요.");
        },error->{if(error!=null)notice("웹 계정 연결이 만료되었거나 중단되었습니다.");});
    }

    void clear(){pending="";pairing="";}
    private void notice(String text){
        new android.os.Handler(service.getMainLooper()).post(()->Toast.makeText(service,text,Toast.LENGTH_LONG).show());
    }
}
