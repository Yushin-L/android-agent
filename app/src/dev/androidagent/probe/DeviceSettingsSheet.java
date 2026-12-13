package dev.androidagent.probe;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.webkit.*;
import java.io.IOException;
import org.json.*;

/** Packaged document with no network access. Device-only tokens never enter the shared site. */
final class DeviceSettingsSheet {
    private static final String ORIGIN="https://device.android-agent.invalid";
    private final Activity host;
    private final AgentService service;
    private final String page,origin,space;
    private WebMessagePort port;
    private boolean busy;
    DeviceSettingsSheet(Activity host,AgentService service,String page,String origin,String space){
        this.host=host;this.service=service;this.page=page;this.origin=origin;this.space=space;
    }
    Dialog show()throws IOException{
        Dialog dialog=new Dialog(host,host.getApplicationInfo().theme);
        WebView view=new WebView(host);
        view.getSettings().setJavaScriptEnabled(true);view.getSettings().setBlockNetworkLoads(true);
        view.getSettings().setAllowFileAccess(false);view.getSettings().setAllowContentAccess(false);
        view.setWebChromeClient(new WebChromeClient());
        view.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public void onPageFinished(WebView v,String url){
                if(!url.equals(ORIGIN+"/")||port!=null)return;
                WebMessagePort[] channel=v.createWebMessageChannel();port=channel[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
                    @Override public void onMessage(WebMessagePort p,WebMessage message){
                        if(port!=p||!dialog.isShowing())return;
                        try{
                            JSONObject request=new JSONObject(message.getData());String action=request.getString("action");
                            if(action.equals("back")){dialog.dismiss();return;}
                            if(busy)return;
                            if(page.equals("account")&&action.equals("webLink")){
                                service.webLink.show(host);
                                p.postMessage(new WebMessage(new JSONObject().put("message",service.account)
                                    .put("connected","ChatGPT 연결됨".equals(service.account)).toString()));
                                return;
                            }
                            busy=true;
                            JSONObject fields=request.getJSONObject("fields"),state=new JSONObject();
                            service.submit(()->execute(action,fields,state),error->{
                                busy=false;if(port!=p||!dialog.isShowing())return;
                                try{
                                    if(error!=null){state.put("error","요청을 처리하지 못했습니다. 연결 상태와 입력값을 확인하세요.");}
                                    if(error==null&&page.equals("account")&&action.equals("login")){
                                        host.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(service.loginUrl)));
                                    }
                                    p.postMessage(new WebMessage(state.toString()));
                                }catch(Exception failed){p.postMessage(new WebMessage("{\"error\":\"계정 로그인 화면을 열 수 없습니다.\"}"));}
                            });
                        }catch(Exception ignored){}
                    }
                });
                v.postWebMessage(new WebMessage(page,new WebMessagePort[]{channel[1]}),Uri.parse(ORIGIN));
            }
        });
        String html;
        try(java.io.InputStream in=host.getAssets().open("shared-ui/device.html");java.util.Scanner scan=new java.util.Scanner(in,"UTF-8")){
            html=scan.useDelimiter("\\A").next();
        }
        dialog.setContentView(view);dialog.setOnDismissListener(d->{if(port!=null){port.close();port=null;}view.stopLoading();view.destroy();});
        dialog.show();
        if(android.os.Build.VERSION.SDK_INT>=35)view.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.ime()|android.view.WindowInsets.Type.displayCutout());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;
        });
        view.loadDataWithBaseURL(ORIGIN+"/",html,"text/html","UTF-8",ORIGIN+"/");return dialog;
    }
    private void execute(String action,JSONObject fields,JSONObject state)throws Exception{
        switch(page){
            case "credentials":
                CredentialVault vault=service.credentials;
                synchronized(vault){
                    if(action.equals("create"))vault.save(fields.getString("name"),fields.getString("origin"),fields.getString("header"),fields.getBoolean("bearer"),fields.getString("token"),false);
                    else if(action.equals("delete")||action.equals("replace")){
                        JSONObject selected=null;JSONArray records=vault.list();
                        for(int i=0;i<records.length();i++){JSONObject item=records.getJSONObject(i);if(item.getString("name").equals(fields.getString("name")))selected=item;}
                        if(selected==null||!selected.getString("updatedAt").equals(fields.getString("revision")))throw new IOException();
                        if(action.equals("delete"))vault.remove(selected.getString("name"));
                        else vault.save(selected.getString("name"),selected.getString("origin"),selected.getString("header"),selected.getBoolean("bearer"),fields.getString("token"),true);
                    }else if(!action.equals("read"))throw new IOException();
                    state.put("rows",vault.list()).put("message","이 휴대폰에만 저장됩니다.");
                }break;
            case "account":
                if(action.equals("login"))service.login();
                else if(action.equals("logout"))service.logout();
                else if(action.equals("read"))service.refreshAccount();else throw new IOException();
                state.put("message",service.account).put("connected","ChatGPT 연결됨".equals(service.account));break;
            case "servers":
                FeedbackClient feedback=new FeedbackClient(host);
                if(action.equals("pair"))feedback.pair(fields.getString("code"));
                else if(action.equals("disconnect"))feedback.disconnect();else if(!action.equals("read"))throw new IOException();
                state.put("connected",feedback.connected()).put("message",feedback.connected()?"연결됨":"연결되지 않음");break;
            case "permissions":
                String owner=service.sharedPhone.workspaceForSettings(origin,space);
                if(action.equals("set"))service.setPolicy(owner,fields.getString("mode"));
                else if(action.equals("revoke"))service.revokePolicy(owner);else if(!action.equals("read"))throw new IOException();
                JSONObject policy=service.policy.describe(owner);
                state.put("mode",policy.getString("mode")).put("scopes",policy.getJSONArray("scopes")).put("message","이 작업 공간 · "+service.store.get(owner).optString("name"));break;
            default:throw new IOException();
        }
    }
}
