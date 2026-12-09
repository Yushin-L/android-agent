package dev.androidagent.probe;

import android.app.KeyguardManager;
import android.content.*;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

/** Opt-in overlay entry point. Conversation, permissions and keyboard stay in an Activity. */
final class FloatingEntry {
    private final AgentService service;
    private final WindowManager windows;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private Button bubble;
    private WindowManager.LayoutParams position;
    private boolean panelVisible,closed;
    private final Runnable check=new Runnable(){public void run(){refresh();if(!closed)handler.postDelayed(this,5000);}};
    private final BroadcastReceiver screen=new BroadcastReceiver(){public void onReceive(Context c,Intent i){if(Intent.ACTION_SCREEN_OFF.equals(i.getAction()))hide();else refresh();}};
    FloatingEntry(AgentService service){
        this.service=service;windows=service.getSystemService(WindowManager.class);
        IntentFilter filter=new IntentFilter();filter.addAction(Intent.ACTION_SCREEN_OFF);filter.addAction(Intent.ACTION_USER_PRESENT);filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
        if(Build.VERSION.SDK_INT>=33)service.registerReceiver(screen,filter,Context.RECEIVER_NOT_EXPORTED);else service.registerReceiver(screen,filter);
        handler.post(check);
    }
    boolean enabled(){return service.getSharedPreferences("floating-chat",0).getBoolean("enabled",false);}
    void enabled(boolean value){service.getSharedPreferences("floating-chat",0).edit().putBoolean("enabled",value).apply();refresh();}
    void panelVisible(boolean value){panelVisible=value;refresh();}
    private int dp(int value){return Math.round(value*service.getResources().getDisplayMetrics().density);}
    void refresh(){
        if(closed)return;
        boolean unlocked=service.getSystemService(PowerManager.class).isInteractive()&&!service.getSystemService(KeyguardManager.class).isKeyguardLocked();
        if(!enabled()||!Settings.canDrawOverlays(service)||!service.backgroundRunning()||panelVisible||!unlocked){hide();return;}
        if(bubble!=null){clamp();try{windows.updateViewLayout(bubble,position);}catch(RuntimeException e){hide();}return;}
        bubble=new Button(new ContextThemeWrapper(service,service.getResources().getIdentifier("AppTheme","style",service.getPackageName())));
        bubble.setText("대화");bubble.setTextSize(14);bubble.setAllCaps(false);bubble.setTextColor(0xfff8faf9);bubble.setPadding(0,0,0,0);
        bubble.setContentDescription("대화창 열기. 길게 누르면 대화 버튼 숨기기");
        GradientDrawable surface=new GradientDrawable();surface.setColor(0xff087f5b);surface.setCornerRadius(dp(28));
        bubble.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x44ffffff),surface,null));
        position=new WindowManager.LayoutParams(dp(56),dp(56),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        position.gravity=Gravity.TOP|Gravity.LEFT;
        SharedPreferences prefs=service.getSharedPreferences("floating-chat",0);
        position.x=prefs.getInt("x",service.getResources().getDisplayMetrics().widthPixels-dp(68));position.y=prefs.getInt("y",dp(180));clamp();
        bubble.setOnClickListener(v->{
            if(!Settings.canDrawOverlays(service)){hide();return;}
            // Keep the visible overlay until Activity.onResume; a denied launch must not strand the user.
            try{service.startActivity(new Intent(service,FloatingChatActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
            catch(RuntimeException e){Toast.makeText(service,"대화창을 열 수 없습니다. 앱에서 다시 열어 주세요",Toast.LENGTH_SHORT).show();}
        });
        bubble.setOnLongClickListener(v->{enabled(false);Toast.makeText(service,"대화 버튼을 숨겼습니다. 앱 설정에서 다시 켤 수 있습니다",Toast.LENGTH_SHORT).show();return true;});
        bubble.setOnTouchListener(new View.OnTouchListener(){
            float downX,downY;int startX,startY;boolean dragging;
            public boolean onTouch(View view,android.view.MotionEvent event){
                if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN){downX=event.getRawX();downY=event.getRawY();startX=position.x;startY=position.y;dragging=false;return false;}
                if(event.getActionMasked()==android.view.MotionEvent.ACTION_MOVE){
                    if(Math.hypot(event.getRawX()-downX,event.getRawY()-downY)>ViewConfiguration.get(service).getScaledTouchSlop()){dragging=true;view.cancelLongPress();view.setPressed(false);}
                    if(dragging&&bubble!=null){position.x=startX+Math.round(event.getRawX()-downX);position.y=startY+Math.round(event.getRawY()-downY);clamp();try{windows.updateViewLayout(bubble,position);}catch(RuntimeException e){hide();}return true;}
                }
                if((event.getActionMasked()==android.view.MotionEvent.ACTION_UP||event.getActionMasked()==android.view.MotionEvent.ACTION_CANCEL)&&dragging){service.getSharedPreferences("floating-chat",0).edit().putInt("x",position.x).putInt("y",position.y).apply();view.setPressed(false);return true;}
                return false;
            }
        });
        try{windows.addView(bubble,position);}catch(RuntimeException e){bubble=null;Toast.makeText(service,"대화 버튼을 표시하지 못했습니다. 표시 권한을 확인해 주세요",Toast.LENGTH_SHORT).show();enabled(false);}
    }
    private void clamp(){android.util.DisplayMetrics m=service.getResources().getDisplayMetrics();position.x=Math.max(0,Math.min(position.x,m.widthPixels-dp(56)));position.y=Math.max(0,Math.min(position.y,m.heightPixels-dp(112)));}
    private void hide(){if(bubble!=null){try{windows.removeViewImmediate(bubble);}catch(RuntimeException ignored){}bubble=null;}}
    void close(){closed=true;handler.removeCallbacksAndMessages(null);hide();service.unregisterReceiver(screen);}
}
