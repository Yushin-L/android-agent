package dev.androidagent.probe;

import android.app.Activity;
import android.os.Bundle;
import android.content.res.Configuration;
import android.graphics.Color;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** Foreground transport experiment using packaged code. No native execution bridge or account access. Fixed signaling transport only. */
public final class ConnectionProbeActivity extends Activity {
    private static final String HOST="appassets.androidplatform.net";
    private WebView web;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        boolean dark=(getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(dark?0xff151c18:0xfff8faf9);
        root.setOnApplyWindowInsetsListener((v,insets)->{v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets;});
        Button back=new Button(this);back.setText("설정으로 돌아가기");back.setMinHeight((int)(48*getResources().getDisplayMetrics().density));back.setOnClickListener(v->finish());root.addView(back);
        web=new WebView(this);web.setBackgroundColor(dark?0xff151c18:Color.WHITE);
        WebSettings settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(false);settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);settings.setJavaScriptCanOpenWindowsAutomatically(false);settings.setSupportMultipleWindows(false);settings.setTextZoom(Math.round(getResources().getConfiguration().fontScale*100));settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                String path=request.getUrl().getPath();String asset=null,mime=null;
                if(request.getMethod().equals("GET")&&"https".equals(request.getUrl().getScheme())&&HOST.equals(request.getUrl().getHost())&&request.getUrl().getPort()==-1){
                    if("/connection-probe/signal".equals(path))return ConnectionSignal.forward(request.getUrl().getQueryParameter("payload"));
                    if("/connection-probe/signaling.js".equals(path)){asset="connection-probe/signaling.js";mime="application/javascript";}
                    else if("/connection-probe/index.html".equals(path)){asset="connection-probe/index.html";mime="text/html";}
                    else if("/connection-probe/diagnostics.js".equals(path)){asset="connection-probe/diagnostics.js";mime="application/javascript";}
                    else if("/connection-probe/probe.js".equals(path)){asset="connection-probe/probe.js";mime="application/javascript";}
                    else if("/connection-probe/style.css".equals(path)){asset="connection-probe/style.css";mime="text/css";}
                    else if("/fonts/Pretendard-Regular.otf".equals(path)){asset="fonts/Pretendard-Regular.otf";mime="font/otf";}
                }
                try{if(asset!=null){Map<String,String> headers=new HashMap<>();headers.put("Cache-Control","no-store");headers.put("X-Content-Type-Options","nosniff");headers.put("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-src 'none'");return new WebResourceResponse(mime,"UTF-8",200,"OK",headers,getAssets().open(asset));}}catch(IOException ignored){}
                return new WebResourceResponse("text/plain","UTF-8",403,"Forbidden",Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
        });
        web.setWebChromeClient(new WebChromeClient(){@Override public void onPermissionRequest(PermissionRequest request){request.deny();}});
        root.addView(web,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        web.loadUrl("https://"+HOST+"/connection-probe/index.html?theme="+(dark?"dark":"light"));
    }
    @Override protected void onPause(){if(web!=null)web.onPause();super.onPause();}
    @Override protected void onResume(){super.onResume();if(web!=null)web.onResume();}
    @Override protected void onDestroy(){if(web!=null){web.stopLoading();web.loadUrl("about:blank");web.destroy();web=null;}super.onDestroy();}
}
