package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.*;
import android.widget.*;
import java.net.URI;
import org.json.*;

/** Shared mobile UI with an origin-bound settings channel for the top-level document. */
public class SharedChatActivity extends Activity {
    static final String DEFAULT_ORIGIN="https://168.107.63.17";
    private RemotePairStore config;
    private WebView browser;
    private ValueCallback<Uri[]> chooser;
    private String downloadUrl;
    private static final int PICK_FILE=81,SAVE_FILE=82;
    private String chat="",request="";
    private AgentService service;
    private boolean resumed;
    private Dialog deviceSheet;
    private boolean floating(){return this instanceof FloatingChatActivity;}
    private boolean quick(){return this instanceof WidgetPanelActivity;}
    private void panelVisibility(){if(floating()&&service!=null&&service.floating!=null)service.floating.panelVisible(resumed);}
    @Override protected void onResume(){super.onResume();resumed=true;panelVisibility();}
    @Override protected void onPause(){resumed=false;panelVisibility();super.onPause();}

    private boolean bound;
    private final PhoneFolderPicker folders=new PhoneFolderPicker(this);
    private WebMessagePort settingsPort;
    private String origin="";
    private final ServiceConnection binding=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,android.os.IBinder binder){service=((AgentService.LocalBinder)binder).service();panelVisibility();}
        public void onServiceDisconnected(ComponentName name){service=null;}
    };
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if(intent.getData()==null&&!intent.hasExtra("space"))return;
        setIntent(intent);recreate();
    }
    private static boolean id(String value){return value!=null&&value.matches("[a-f0-9-]{36}");}
    private boolean mainDocument(String value){
        if(value==null)return false;
        Uri u=Uri.parse(value);
        return !origin.isEmpty()&&origin.equals(u.getScheme()+"://"+u.getEncodedAuthority())&&"/shared/".equals(u.getEncodedPath());
    }
    private void closePort(){folders.close();if(settingsPort!=null){settingsPort.close();settingsPort=null;}}
    private void connectSettings(WebView view){
        closePort();
        WebMessagePort[] pair=view.createWebMessageChannel();
        final WebMessagePort port=settingsPort=pair[0];
        port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
            @Override public void onMessage(WebMessagePort from,WebMessage message){
                if(port!=settingsPort||!mainDocument(view.getUrl())||message.getData()==null||message.getData().length()>24000)return;
                try{
                    JSONObject call=new JSONObject(message.getData());String id=call.getString("id"),action=call.getString("action");
                    JSONObject fields=call.getJSONObject("fields"),reply=new JSONObject().put("id",id);
                    if(floating()&&("collapse".equals(action)||"disable".equals(action))){
                        if(action.equals("disable")&&service!=null&&service.floating!=null)service.floating.enabled(false);finish();return;
                    }
                    if("choose_widget_chat".equals(action)){
                        final int widget=getIntent().getIntExtra("selectForWidget",-1);
                        if(service==null||!ChatWidget.valid(SharedChatActivity.this,widget))throw new IllegalStateException();
                        AgentService active=service;
                        active.submit(()->{
                            JSONObject cfg=config.read();if(cfg==null||!origin.equals(cfg.optString("origin")))throw new java.io.IOException();
                            String local=active.sharedPhone.selectChatById(cfg,fields.getString("chat"));
                            WidgetState.select(SharedChatActivity.this,widget,local,active.store.get(local).getString("activeSession"));active.changed();
                        },error->{
                            if(port!=settingsPort)return;
                            if(error!=null){Toast.makeText(SharedChatActivity.this,"위젯에 대화를 연결하지 못했습니다.",Toast.LENGTH_SHORT).show();return;}
                            String next=getIntent().getStringExtra("afterSelect");
                            if(java.util.Arrays.asList("new","compose","open","attach").contains(next))startActivity(ChatWidget.entry(SharedChatActivity.this,widget,next));
                            finish();
                        });return;
                    }
                    if("widget_done".equals(action)&&quick()){finish();return;}
                    if("pick_folder".equals(action)){
                        try{folders.pick(port,id);}catch(Exception e){port.postMessage(new WebMessage(reply.put("error","폴더 선택기를 열 수 없습니다.").toString()));}
                        return;
                    }
                    final AgentService active=service;
                    if(active==null){port.postMessage(new WebMessage(reply.put("error","폰 에이전트를 준비하고 있습니다. 다시 시도하세요.").toString()));return;}
                    if(action.equals("device_info")&&!active.backgroundRunning()){
                        port.postMessage(new WebMessage(reply.put("result",PhonePreferences.handle(active,null,action,fields)).toString()));return;
                    }
                    active.submit(()->{
                        JSONObject cfg=config.read();
                        if(cfg==null||!origin.equals(cfg.getString("origin")))throw new java.io.IOException();
                        reply.put("result",PhonePreferences.handle(active,cfg,action,fields));
                    },error->{
                        if(port!=settingsPort||!mainDocument(view.getUrl()))return;
                        try{
                            if(error!=null)reply.put("error",action.startsWith("credential_")&&"공유 서버 응답 409".equals(error.getMessage())?
                                "같은 이름이 있거나 항목이 변경되었습니다. 목록을 다시 확인하세요.":"휴대폰에서 요청을 처리하지 못했습니다. 계정과 연결 상태를 확인하세요.");
                            port.postMessage(new WebMessage(reply.toString()));
                        }catch(Exception ignored){}
                    });
                }catch(Exception ignored){}
            }
        });
        view.postWebMessage(new WebMessage("android-agent-settings",new WebMessagePort[]{pair[1]}),Uri.parse(origin));
    }
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);config=new RemotePairStore(this,"shared-device.bin");
        if(android.os.Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::onBackPressed);
        if(floating()){
            android.util.DisplayMetrics size=getResources().getDisplayMetrics();
            getWindow().setGravity(android.view.Gravity.CENTER);
            getWindow().setLayout(Math.min(size.widthPixels,(int)(600*size.density)),(int)(size.heightPixels*.82));
        }
        if(!quick()&&!floating()&&android.os.Build.VERSION.SDK_INT>=35){
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().getDecorView().setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets safe=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout()|android.view.WindowInsets.Type.ime());
                v.setPadding(safe.left,safe.top,safe.right,safe.bottom);return insets;
            });
        }
        if(getIntent().getData()!=null){chat=getIntent().getData().getLastPathSegment();request=getIntent().getData().getQueryParameter("request");}
        JSONObject cfg=config.read();
        if(cfg==null)setup();
        else if(getIntent().getBooleanExtra("pairOnly",false))finish();
        else if(getIntent().hasExtra("origin")&&!cfg.optString("origin").equals(getIntent().getStringExtra("origin")))finish();
        else open(cfg);
    }
    protected void showPage(android.view.View page){setContentView(page);}
    private void setup(){
        closePort();
        if(browser!=null){setContentView(new android.view.View(this));browser.destroy();}
        final WebView page=browser=new WebView(this);
        showPage(page);
        page.getSettings().setJavaScriptEnabled(true);
        page.getSettings().setAllowFileAccess(false);page.getSettings().setAllowContentAccess(false);
        String localOrigin="https://pair.android-agent.invalid";
        page.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest req){return true;}
            @Override public void onPageFinished(WebView view,String url){
                if(!url.equals(localOrigin+"/")||view!=browser)return;
                WebMessagePort[] pair=view.createWebMessageChannel();final WebMessagePort port=settingsPort=pair[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
                    private boolean pending;
                    @Override public void onMessage(WebMessagePort source,WebMessage msg){
                        if(pending||port!=settingsPort||isFinishing()||isDestroyed())return;
                        try{
                            JSONObject input=new JSONObject(msg.getData());
                            URI address=new URI(input.getString("origin"));
                            if(!"https".equals(address.getScheme())||address.getHost()==null||address.getUserInfo()!=null||address.getFragment()!=null||address.getQuery()!=null||!(address.getPath().isEmpty()||address.getPath().equals("/")))throw new Exception();
                            String code=input.getString("code");if(!code.matches("[0-9]{6}"))throw new Exception();
                            JSONObject cfg=new JSONObject().put("origin","https://"+address.getRawAuthority()).put("token",code).put("expires",4102444800L);
                            pending=true;
                            new Thread(()->{
                                try{
                                    cfg.put("token",SharedPhone.api(cfg,"pair_phone",new JSONObject()).getString("token"));config.save(cfg);
                                    runOnUiThread(()->{
                                        if(port!=settingsPort||isFinishing()||isDestroyed())return;
                                        closePort();if(getIntent().getBooleanExtra("pairOnly",false))finish();else open(cfg);
                                    });
                                }catch(Exception error){runOnUiThread(()->{
                                    pending=false;if(port==settingsPort)port.postMessage(new WebMessage("연결하지 못했습니다. 서버 주소와 연결 코드를 확인하세요."));
                                });}
                            },"phone-pair").start();
                        }catch(Exception error){port.postMessage(new WebMessage("HTTPS 서버 주소와 숫자 6자리를 확인하세요."));}
                    }
                });
                view.postWebMessage(new WebMessage("pair-phone",new WebMessagePort[]{pair[1]}),Uri.parse(localOrigin));
            }
        });
        try(java.io.InputStream input=getAssets().open("shared-ui/pair.html");java.util.Scanner scanner=new java.util.Scanner(input,"UTF-8")){
            page.loadDataWithBaseURL(localOrigin+"/",scanner.useDelimiter("\\A").next(),"text/html","UTF-8",localOrigin+"/");
        }catch(java.io.IOException error){finish();}
    }
    private void open(JSONObject cfg){
        origin=cfg.optString("origin");
        if(!bound){
            Intent agent=new Intent(this,AgentService.class).setAction(AgentLifetime.START);
            startForegroundService(agent);bound=bindService(agent,binding,BIND_AUTO_CREATE);
            if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED&&!getSharedPreferences("lifetime",0).getBoolean("notificationAsked",false)){
                getSharedPreferences("lifetime",0).edit().putBoolean("notificationAsked",true).apply();requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},71);
            }
        }
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);
        if(browser!=null){setContentView(new android.view.View(this));browser.destroy();}
        browser=new WebView(this);
        // Let the launcher show through the unused part of the widget composer.
        if(quick())browser.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        page.addView(browser,new LinearLayout.LayoutParams(-1,0,1));showPage(page);
        browser.getSettings().setJavaScriptEnabled(true);browser.getSettings().setDomStorageEnabled(true);
        browser.getSettings().setAllowFileAccess(false);browser.getSettings().setAllowContentAccess(false);
        browser.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onShowFileChooser(WebView view,ValueCallback<Uri[]> result,FileChooserParams params){
                if(chooser!=null)chooser.onReceiveValue(null);
                chooser=result;
                try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,params.getMode()==FileChooserParams.MODE_OPEN_MULTIPLE),PICK_FILE);}
                catch(ActivityNotFoundException e){chooser.onReceiveValue(null);chooser=null;}
                return true;
            }
        });
        browser.setDownloadListener((url,userAgent,disposition,mime,size)->{
            Uri uri=Uri.parse(url);
            if(!origin.equals(uri.getScheme()+"://"+uri.getEncodedAuthority())||!"/shared/file".equals(uri.getPath()))return;
            downloadUrl=url;
            String name="파일";
            if(disposition!=null&&disposition.contains("filename*=UTF-8''"))name=Uri.decode(disposition.substring(disposition.indexOf("filename*=UTF-8''")+17));
            try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,name),SAVE_FILE);}
            catch(ActivityNotFoundException e){downloadUrl=null;}
        });
        browser.setWebViewClient(new WebViewClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest req){
                Uri url=req.getUrl();String path=url.getEncodedPath();
                if(origin.equals(url.getScheme()+"://"+url.getEncodedAuthority())&&path!=null&&path.startsWith("/shared/android-folder/"))return folders.read(path);
                return null;
            }
            @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){closePort();}
            @Override public void onPageFinished(WebView view,String url){if(mainDocument(url)&&mainDocument(view.getUrl()))connectSettings(view);}
            @Override public void onReceivedError(WebView view,WebResourceRequest req,WebResourceError err){
                if(req.isForMainFrame()&&mainDocument(req.getUrl().toString())&&!isFinishing())
                    new AlertDialog.Builder(SharedChatActivity.this).setMessage("서버에 연결하지 못했습니다.").setPositiveButton("다시 시도",(d,w)->view.reload()).setNegativeButton("닫기",null).show();
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                Uri url=request.getUrl();
                if(origin.equals(url.getScheme()+"://"+url.getEncodedAuthority())&&request.isForMainFrame()&&request.hasGesture()){
                    if("/shared/calendar/manage".equals(url.getEncodedPath())&&id(url.getQueryParameter("space"))){
                        try{startActivity(new Intent(Intent.ACTION_VIEW,url));}
                        catch(ActivityNotFoundException missing){Toast.makeText(SharedChatActivity.this,"브라우저를 열 수 없습니다.",Toast.LENGTH_SHORT).show();}
                        return true;
                    }
                    if("/shared/reconnect-device".equals(url.getPath())){closePort();setup();return true;}
                    if("/shared/disconnect-device".equals(url.getPath())){disconnect(SharedChatActivity.this,config,cfg,SharedChatActivity.this::finish);return true;}
                    if("/shared/device-action".equals(url.getPath())){
                        String action=url.getQueryParameter("action");
                        Intent settings=null;
                        if("notifications".equals(action))settings=new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName());
                        if("battery".equals(action))settings=new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                        if("update".equals(action))settings=new Intent(Intent.ACTION_VIEW,Uri.parse(DEFAULT_ORIGIN+"/android-agent/"));
                        if(settings!=null)try{startActivity(settings);}catch(ActivityNotFoundException ignored){Toast.makeText(SharedChatActivity.this,"설정을 열 수 없습니다.",Toast.LENGTH_SHORT).show();}
                        if("service".equals(action)){
                            if(service!=null&&service.backgroundRunning())new AlertDialog.Builder(SharedChatActivity.this).setMessage("폰에서 실행 중인 에이전트를 종료할까요?").setNegativeButton("취소",null).setPositiveButton("종료",(d,w)->{if(service!=null)service.stopBackground();}).show();
                            else startForegroundService(new Intent(SharedChatActivity.this,AgentService.class).setAction(AgentLifetime.START));
                        }
                        return true;
                    }
                    if("/shared/native-settings".equals(url.getPath())){
                        String space=url.getQueryParameter("space"),pageName=url.getQueryParameter("page");
                        if(java.util.Arrays.asList("migrate","account","servers").contains(pageName)||"permissions".equals(pageName)&&id(space)){
                            try{if(service==null)throw new java.io.IOException();deviceSheet=new DeviceSettingsSheet(SharedChatActivity.this,service,pageName,origin,space).show();}
                            catch(Exception error){Toast.makeText(SharedChatActivity.this,"기기 설정을 준비하고 있습니다. 다시 시도하세요.",Toast.LENGTH_SHORT).show();}
                            return true;
                        }
                        if("widget".equals(pageName)){
                            android.appwidget.AppWidgetManager widgets=android.appwidget.AppWidgetManager.getInstance(SharedChatActivity.this);
                            if(widgets.isRequestPinAppWidgetSupported())widgets.requestPinAppWidget(new ComponentName(SharedChatActivity.this,ChatWidget.class),null,null);
                            else Toast.makeText(SharedChatActivity.this,"홈 화면의 위젯 목록에서 Android Agent를 추가하세요.",Toast.LENGTH_LONG).show();
                            return true;
                        }
                        if((id(space)&&("model".equals(pageName)||"permissions".equals(pageName)))||java.util.Arrays.asList("account","background","servers","about","widget","apps","settings").contains(pageName))
                            startActivity(new Intent(SharedChatActivity.this,SharedSettingsActivity.class).putExtra("origin",origin)
                                .putExtra("sharedSpace",space).putExtra("sharedPage",pageName).putExtra("deviceLeaf",true));
                        return true;
                    }
                    if("/shared/device-review".equals(url.getPath())&&id(url.getQueryParameter("chat"))){
                        startActivity(new Intent(SharedChatActivity.this,SharedSettingsActivity.class).putExtra("origin",origin).putExtra("sharedPage","chat").putExtra("reviewOnly",true).putExtra("sharedChat",url.getQueryParameter("chat")));return true;
                    }
                    if("/shared/workspaces".equals(url.getPath())){view.evaluateJavascript("document.getElementById('toggleNav').click()",null);return true;}
                }
                if(origin.equals(url.getScheme()+"://"+url.getEncodedAuthority())&&"/shared/intent-review".equals(url.getPath())){
                    if(request.isForMainFrame()&&request.hasGesture())SharedIntentReview.open(SharedChatActivity.this,cfg,url);
                    return true;
                }
                if(request.isForMainFrame()&&!origin.equals(url.getScheme()+"://"+url.getEncodedAuthority())&&request.hasGesture()&&"https".equals(url.getScheme())){
                    try{startActivity(new Intent(Intent.ACTION_VIEW,url));}catch(ActivityNotFoundException ignored){}
                    return true;
                }
                if(request.isForMainFrame()&&origin.equals(url.getScheme()+"://"+url.getEncodedAuthority())&&"/shared/file".equals(url.getEncodedPath()))return false;
                return request.isForMainFrame()?!mainDocument(url.toString()):!origin.equals(url.getScheme()+"://"+url.getEncodedAuthority())||!url.getPath().startsWith("/shared/");
            }
        });
        android.content.SharedPreferences nav=getSharedPreferences("navigation",0);
        if(!id(chat)&&getIntent().getStringExtra("space")==null&&!nav.getBoolean("sharedHomeMigrated",false)){
            String local=nav.getString("session","");
            String link=getSharedPreferences("shared-turns",0).getString("chat:"+local,"");
            if(link.startsWith(origin+"/")&&id(link.substring(origin.length()+1)))chat=link.substring(origin.length()+1);
        }
        nav.edit().putBoolean("sharedHomeMigrated",true).apply();
        String url=origin+"/shared/"+(chat!=null&&chat.matches("[a-f0-9-]{36}")?"?chat="+chat:"")+(request!=null&&request.matches("[a-f0-9-]{36}")?"&request="+request:"");
        String space=getIntent().getStringExtra("space");
        final String target=space!=null&&space.matches("[a-f0-9-]{36}")?origin+"/shared/?space="+space:url;
        Uri.Builder pageURL=Uri.parse(target).buildUpon().appendQueryParameter("client","android84").appendQueryParameter("sharedKeys","1").appendQueryParameter("schedules","1");
        Uri notice=getIntent().getData();
        if(notice!=null&&"scheduled".equals(notice.getAuthority())&&id(notice.getQueryParameter("scheduleId"))&&id(notice.getQueryParameter("scheduleRun"))){
            pageURL.appendQueryParameter("scheduleId",notice.getQueryParameter("scheduleId")).appendQueryParameter("scheduleRun",notice.getQueryParameter("scheduleRun"));
            getIntent().setData(null);
        }
        if(getIntent().hasExtra("selectForWidget"))pageURL.appendQueryParameter("entryMode","widgetSelect");
        if(floating())pageURL.appendQueryParameter("entryMode","floating");
        if(quick())pageURL.appendQueryParameter("entryMode","compose");
        CookieManager cookies=CookieManager.getInstance();
        cookies.setCookie(origin+"/shared/","web_session=; Max-Age=0; Path=/shared/; Secure; HttpOnly",ignored->
            cookies.setCookie(origin+"/shared/","shared="+cfg.optString("token")+"; Secure; HttpOnly; SameSite=Strict; Path=/shared/",
                accepted->{if(!isFinishing()&&browser!=null&&accepted)browser.loadUrl(pageURL.build().toString());}));

    }
    @Override public void onBackPressed(){
        if(browser==null){finish();return;}
        browser.evaluateJavascript("Boolean(window.backFromSharedUI?.() || window.backFromSharedFiles?.())",value->{if(!"true".equals(value))finish();});
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        Uri uri=result==RESULT_OK&&data!=null?data.getData():null;
        if(request==PhoneFolderPicker.REQUEST){folders.result(uri);return;}
        if(request==PICK_FILE&&chooser!=null){ClipData clip=result==RESULT_OK&&data!=null?data.getClipData():null;
            Uri[] picks=uri==null?null:new Uri[]{uri};
            if(clip!=null){picks=new Uri[clip.getItemCount()];for(int i=0;i<picks.length;i++)picks[i]=clip.getItemAt(i).getUri();}
            chooser.onReceiveValue(picks);chooser=null;}
        if(request==SAVE_FILE&&uri!=null&&downloadUrl!=null){
            String url=downloadUrl;downloadUrl=null;
            JSONObject cfg=config.read();if(cfg==null||!url.startsWith(cfg.optString("origin")+"/shared/file?"))return;
            new Thread(()->{
                try{
                    javax.net.ssl.HttpsURLConnection c=SharedFiles.connection(cfg,Uri.parse(url));
                    try{
                        if(c.getResponseCode()!=200)throw new java.io.IOException();
                        try(java.io.InputStream in=c.getInputStream();java.io.OutputStream out=getContentResolver().openOutputStream(uri)){
                            byte[] buf=new byte[32768];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
                        }
                    }finally{c.disconnect();}
                    runOnUiThread(()->Toast.makeText(this,"파일을 저장했습니다",Toast.LENGTH_SHORT).show());
                }catch(Exception e){runOnUiThread(()->Toast.makeText(this,"다운로드 실패",Toast.LENGTH_LONG).show());}
            }).start();
        }
    }
    static void disconnect(Activity activity,RemotePairStore config,JSONObject cfg,Runnable done){
        new AlertDialog.Builder(activity).setMessage("이 휴대폰의 공유 연결을 해제할까요?")
            .setNegativeButton("취소",null).setPositiveButton("해제",(d,w)->new Thread(()->{
                try{SharedPhone.api(cfg,"revoke",new JSONObject());}
                catch(Exception e){activity.runOnUiThread(()->Toast.makeText(activity,"서버에서 해제하지 못했습니다. 웹 설정에서 휴대폰 연결을 확인하세요.",Toast.LENGTH_LONG).show());}
                config.clear();
                activity.runOnUiThread(()->{
                    CookieManager.getInstance().setCookie(cfg.optString("origin")+"/shared/","shared=; Max-Age=0; Path=/shared/; Secure; HttpOnly");
                    if(!activity.isFinishing()&&!activity.isDestroyed())done.run();
                });
            },"phone-disconnect").start()).show();
    }
    @Override protected void onDestroy(){if(deviceSheet!=null)deviceSheet.dismiss();closePort();if(bound)unbindService(binding);if(chooser!=null){chooser.onReceiveValue(null);chooser=null;}if(browser!=null){browser.stopLoading();browser.destroy();browser=null;}super.onDestroy();}
}
