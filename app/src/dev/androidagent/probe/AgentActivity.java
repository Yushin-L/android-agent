package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.json.*;

/** GUI workspaces contain Codex sessions; navigation does not control execution. */
public class AgentActivity extends Activity {
    private AgentService service;
    private FileUi fileUi;
    private AlertDialog approvalDialog;
    private LinearLayout attachmentRows,requestRows;
    private String shownRequests="";
    private String shownAttachments="";
    private String workspace="",session="",screen="home",shownItems="",shownQuestion="";
    private String settingsPage="",settingsReturn="home";
    private Bundle settingsPositions=new Bundle();
    private boolean settingsDiagnostics;
    private Button settingsAccountRow,settingsBackgroundRow;
    private LinearLayout root,body,messages,suggestions;
    private ScrollView scroll;
    private EditText input;
    private TextView status,accountView,modelView;
    private ImageButton send,stop;
    private int bg,surface,ink,muted,accent,onAccent,errorColor;
    private boolean bound,restoring,sending,resumed;
    private String notificationSession="";
    private boolean floatingRequested;
    private long navigationRevision;
    private boolean widgetPrepared,composerFocused;
    private String widgetPickerSpace;
    private Runnable showWidgetWorkspaces;
    private Object pendingWidgetChoice;
    private int widgetId=-1;
    private String widgetAction="compose",draftBaseline="";
    private final java.util.Set<String> creatingSessions=new java.util.HashSet<>();
    private AlertDialog appsDialog;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final SharedChatFeed sharedFeed=new SharedChatFeed(ui,this::refresh,this::removedSelection);
    private final Runnable persistDraft=this::saveUi;
    private Typeface regular=Typeface.DEFAULT,medium=Typeface.DEFAULT,semibold=Typeface.DEFAULT;
    private final java.util.Map<String,MarkdownView> markdownViews=new java.util.HashMap<>();
    private boolean refreshQueued;
    private String appVersion(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception e){return "알 수 없음";}}
    private final java.util.ArrayList<Bundle> nativeResults=new java.util.ArrayList<>();
    private void nativeResult(Bundle result){
        if(service==null){if(nativeResults.size()<16)nativeResults.add(result);return;}
        if(result.getBoolean("permission"))service.permissionResult(this,result.getInt("request"));
        else service.activityResult(result.getInt("request"),result.getInt("result"),result.getParcelable("data"));
    }
    private final Runnable refresh=()->{if(isDestroyed())return;if(!refreshQueued){refreshQueued=true;ui.postDelayed(()->{refreshQueued=false;refresh();},100);}};
    private final ServiceConnection binding=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){
            service=((AgentService.LocalBinder)binder).service();service.observe(refresh);fileUi.bind(service);
            for(Bundle result:new java.util.ArrayList<>(nativeResults))nativeResult(result);nativeResults.clear();
            if(hasSharedPage()){openSharedPage();return;}if(widgetComposer())prepareWidget();else restoreLocation();if(isFinishing())return;if(floatingRequested)prepareFloating();if(floatingChat()&&resumed)service.floating.panelVisible(true);render();
            service.submit(service::refreshAccount,e->{if(e!=null)toast("계정 연결을 확인하지 못했습니다");});
            if(!session.isEmpty())loadSession();
        }
        public void onServiceDisconnected(ComponentName name){service=null;render();}
    };
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);fileUi=new FileUi(this,saved,this::refresh);
        if(saved!=null){java.util.ArrayList<Bundle> results=saved.getParcelableArrayList("nativeResults");if(results!=null)nativeResults.addAll(results);}
        if(saved!=null){workspace=saved.getString("workspace","");session=saved.getString("session","");screen=saved.getString("screen","home");settingsPage=saved.getString("settingsPage","");settingsReturn=saved.getString("settingsReturn","home");settingsDiagnostics=saved.getBoolean("settingsDiagnostics");Bundle positions=saved.getBundle("settingsPositions");if(positions!=null)settingsPositions=positions;}
        if(saved==null&&!widgetComposer()){SharedPreferences last=getSharedPreferences("navigation",0);workspace=last.getString("workspace","");session=last.getString("session","");if(!workspace.isEmpty())screen="chat";}
        widgetId=getIntent().getIntExtra("widgetId",-1);widgetAction=getIntent().getStringExtra("widgetAction");if(widgetAction==null)widgetAction="compose";
        if(saved!=null){
            widgetAction=saved.getString("widgetAction",widgetAction);
            widgetPickerSpace=saved.getString("widgetPickerSpace");
        }
        widgetPrepared=saved!=null&&saved.getBoolean("widgetPrepared",false);
        navigationRevision=getSharedPreferences("navigation",0).getLong("revision",0);
        notificationSession=getIntent().getStringExtra("session");
        floatingRequested=saved==null?floatingChat():saved.getBoolean("floatingRequested",false);
        if(floatingRequested||widgetComposer())notificationSession="";
        boolean reviewingWidget=widgetComposer()&&(widgetAction.equals("requests")||widgetAction.equals("reviewing"));
        if(reviewingWidget)composerFocused=true;
        boolean dark=(getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        bg=dark?0xff151c18:0xfff8faf9;surface=dark?0xff202C25:0xffedf3f0;ink=dark?0xffe9f2ec:0xff18221D;
        muted=dark?0xffa8bab0:0xff5e6e65;accent=dark?0xff80d9ae:0xff087f5b;onAccent=dark?0xff151c18:0xfff8faf9;errorColor=dark?0xffffb4ab:0xffa12d2d;
        try{regular=Typeface.createFromAsset(getAssets(),"fonts/Pretendard-Regular.otf");medium=Typeface.createFromAsset(getAssets(),"fonts/Pretendard-Medium.otf");semibold=Typeface.createFromAsset(getAssets(),"fonts/Pretendard-SemiBold.otf");}catch(Exception ignored){}
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|(reviewingWidget?WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN:0));
        render();Intent intent=new Intent(this,AgentService.class).setAction(AgentLifetime.START);startForegroundService(intent);bound=bindService(intent,binding,BIND_AUTO_CREATE);
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=android.content.pm.PackageManager.PERMISSION_GRANTED
            &&!getSharedPreferences("lifetime",0).getBoolean("notificationAsked",false)){
            getSharedPreferences("lifetime",0).edit().putBoolean("notificationAsked",true).apply();
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},71);
        }
    }
    private boolean hasSharedPage(){
        return this instanceof SharedSettingsActivity&&getIntent().hasExtra("sharedPage");
    }
    private void openSharedPage(){
        String page=getIntent().getStringExtra("sharedPage"),origin=getIntent().getStringExtra("origin"),space=getIntent().getStringExtra("sharedSpace");
        if(java.util.Arrays.asList("account","background","servers","credentials","about","widget","apps","settings").contains(page)){
            JSONObject cfg=service.sharedPhone.config.read();
            if(cfg==null||!cfg.optString("origin").equals(origin)){finish();return;}
            getIntent().removeExtra("sharedPage");settingsPage=page;screen="settings";
            if(page.equals("apps")||page.equals("widget")||page.equals("settings"))settingsPage="";
            render();
            if(page.equals("apps"))showApps();
            if(page.equals("widget")){pinWidget();finish();}
            return;
        }
        final String[] local=new String[2];
        service.submit(()->{
            if("chat".equals(page)){
                JSONObject cfg=service.sharedPhone.config.read();
                if(cfg==null||!origin.equals(cfg.optString("origin")))throw new java.io.IOException("연결 필요");
                local[0]=service.sharedPhone.selectChatById(cfg,getIntent().getStringExtra("sharedChat"));
            }else local[0]=service.sharedPhone.workspaceForSettings(origin,space);
            local[1]=service.store.get(local[0]).getString("activeSession");
        },error->{
            if(isFinishing()||isDestroyed())return;
            if(error!=null){toast("공유 쓰레드의 앱 설정을 열지 못했습니다");finish();return;}
            getIntent().removeExtra("sharedPage");workspace=local[0];session=local[1];screen="chat";render();
            if("chat".equals(page))loadSession();
            else if("model".equals(page))chooseModel();
            else if("permissions".equals(page))choosePolicy(workspace);
            else if("apps".equals(page))showApps();
            else openSettings();
        });
    }
    private void restoreLocation(){
        try{
            String explicit=getIntent().getStringExtra("workspace");
            if(explicit!=null&&!widgetComposer()){workspace=explicit;session=service.store.get(explicit).getString("activeSession");screen="chat";getIntent().removeExtra("workspace");}
            if(notificationSession!=null&&!notificationSession.isEmpty()){
                String owner=service.store.owner(notificationSession);service.store.select(owner,notificationSession);
                workspace=owner;session=notificationSession;screen="chat";
            }else if(!workspace.isEmpty()){
                JSONObject record=service.store.get(workspace);
                JSONObject cfg=service.sharedPhone.config.read();
                if(cfg!=null&&record.getJSONArray("sessions").length()==0&&!workspace.equals(service.sharedPhone.sharedSpace(cfg,workspace))){
                    workspace="";session="";screen="home";return;
                }
                if(session.isEmpty()||!workspace.equals(service.store.owner(session)))session=record.getString("activeSession");
            }
            if(screen.equals("chat")&&!service.sharedPhone.knownSelection(workspace,session)){workspace="";session="";screen="home";}
            if(!session.isEmpty())service.dismissNotice(session);
        }catch(Exception unavailable){workspace="";session="";screen="home";}
        notificationSession="";
    }
    @Override protected void onNewIntent(Intent intent){
        widgetPickerSpace=null;showWidgetWorkspaces=null;pendingWidgetChoice=null;
        super.onNewIntent(intent);saveUi();setIntent(intent);if(widgetComposer()){input=null;widgetId=intent.getIntExtra("widgetId",-1);widgetAction=intent.getStringExtra("widgetAction");if(widgetAction==null)widgetAction="compose";widgetPrepared=false;composerFocused=false;getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);}floatingRequested=floatingChat();notificationSession=floatingRequested||widgetComposer()?"":intent.getStringExtra("session");
        if(appsDialog!=null){appsDialog.dismiss();appsDialog=null;}
        if(service!=null){if(widgetComposer())prepareWidget();else restoreLocation();if(isFinishing())return;if(floatingRequested)prepareFloating();render();if(!session.isEmpty())loadSession();}
    }
    protected boolean widgetComposer(){return false;}
    private void openWidgetChat(String localSession){
        String chat=service.sharedPhone.linkedChat(localSession);
        if(chat.isEmpty()){toast("선택한 대화를 열 수 없습니다.");return;}
        boolean compact=widgetAction.equals("compose")||widgetAction.equals("attach");
        Intent intent=new Intent(this,compact?WidgetPanelActivity.class:SharedChatActivity.class);
        intent.setData(new android.net.Uri.Builder().scheme("android-agent").authority("shared").appendPath(chat).build());
        startActivity(intent);
    }
    private void prepareWidget(){
        if(widgetPrepared&&!screen.equals("home"))return;
        if(!ChatWidget.valid(this,widgetId)){toast("홈 위젯을 다시 추가해 주세요");finish();return;}
        widgetPrepared=true;
        String owner=WidgetState.selected(this,widgetId);
        try{workspace=owner;session=WidgetState.session(this,widgetId,service.store.get(owner));}
        catch(Exception missing){workspace="";session="";}
        if(widgetAction.equals("select")||workspace.isEmpty()||!service.sharedPhone.knownSelection(owner,session)){
            if(widgetAction.equals("requests")){toast("위젯의 요청을 다시 확인해 주세요.");finish();return;}
            workspace="";session="";screen="widgetPicker";return;
        }
        if(widgetAction.equals("open")||widgetAction.equals("compose")||widgetAction.equals("attach")){openWidgetChat(session);finish();return;}
        screen="chat";
        if(widgetAction.equals("requests")){
            if(!WidgetRequests.matches(getIntent().getStringExtra("workspace"),getIntent().getStringExtra("session"),workspace,session)){
                toast("위젯의 대화가 바뀌었습니다. 현재 실행 요청을 다시 확인해 주세요.");finish();return;
            }
            composerFocused=true;
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        if(widgetAction.equals("new")){widgetAction="compose";session="";newSession();}
    }
    private void pinWidget(){
        android.appwidget.AppWidgetManager manager=android.appwidget.AppWidgetManager.getInstance(this);
        if(manager.isRequestPinAppWidgetSupported())manager.requestPinAppWidget(new ComponentName(this,ChatWidget.class),null,null);
        else toast("One UI 홈을 길게 눌러 위젯 → Android Agent 대화를 추가해 주세요");
    }
    protected boolean floatingChat(){return false;}
    private void collapseChat(){saveUi();finish();}
    private void prepareFloating(){
        if(service.store==null)return;
        floatingRequested=false;
        if(service.sharedPhone.knownSelection(workspace,session))screen="chat";
        else{workspace="";session="";screen="home";}
    }
    private void showApps(){
        saveUi();
        final java.util.List<android.content.pm.ResolveInfo> apps=new java.util.ArrayList<>(getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0));
        apps.removeIf(item->item.activityInfo==null||!item.activityInfo.exported||!item.activityInfo.enabled||!item.activityInfo.applicationInfo.enabled||item.activityInfo.packageName.equals(getPackageName()));
        apps.sort(new android.content.pm.ResolveInfo.DisplayNameComparator(getPackageManager()));
        LinearLayout content=column();EditText search=new EditText(this);search.setSingleLine(true);search.setHint("앱 검색");search.setContentDescription("앱 검색");search.setTextSize(17);search.setTypeface(regular);content.addView(search);
        ListView list=new ListView(this);content.addView(list,new LinearLayout.LayoutParams(-1,dp(320)));
        java.util.List<android.content.pm.ResolveInfo> visible=new java.util.ArrayList<>();
        ArrayAdapter<String> adapter=new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1){@Override public View getView(int position,View recycled,android.view.ViewGroup parent){TextView row=(TextView)super.getView(position,recycled,parent);row.setMinHeight(dp(56));row.setSingleLine(false);row.setTextSize(17);row.setTypeface(regular);row.setTextColor(ink);return row;}};list.setAdapter(adapter);
        Runnable filter=()->{String query=search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);visible.clear();adapter.clear();for(android.content.pm.ResolveInfo app:apps){String label=app.loadLabel(getPackageManager()).toString();if((label+" "+app.activityInfo.packageName).toLowerCase(java.util.Locale.ROOT).contains(query)){visible.add(app);adapter.add(label+"\n"+app.activityInfo.packageName);}}};
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int b,int c){filter.run();}public void afterTextChanged(Editable e){}});filter.run();
        appsDialog=new AlertDialog.Builder(this).setTitle("앱 열기").setView(dialogContent(content)).setNegativeButton("닫기",null).setNeutralButton("시스템 설정",(d,n)->{try{startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));}catch(Exception e){toast("설정을 열 수 없습니다");}}).create();
        list.setOnItemClickListener((parent,view,position,id)->{android.content.pm.ActivityInfo app=visible.get(position).activityInfo;try{startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(new ComponentName(app.packageName,app.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));appsDialog.dismiss();}catch(Exception e){toast("앱을 열 수 없습니다. 삭제 또는 사용 중지 여부를 확인해 주세요");}});
        if(getIntent().getBooleanExtra("deviceLeaf",false))appsDialog.setOnDismissListener(d->finish());
        appsDialog.show();appsDialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }
    int fileColor(String role){switch(role){case "background":return bg;case "surface":return surface;case "muted":return muted;case "accent":return accent;default:return ink;}}
    Typeface fileFont(){return regular;}
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private TextView text(String value,int size){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(ink);t.setTypeface(size>=22?semibold:regular);t.setPadding(0,dp(6),0,dp(6));return t;}
    private Button button(LinearLayout parent,String title,Runnable action){
        Button b=new Button(this);b.setText(title);b.setTextSize(16);b.setTypeface(medium);b.setTextColor(states(muted,accent));b.setBackgroundTintList(states(surface,surface));b.setAllCaps(false);b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));
        b.setOnFocusChangeListener((v,focused)->{v.setForeground(edgeOutline(focused));});
        b.setOnClickListener(v->action.run());parent.addView(b,new LinearLayout.LayoutParams(-1,-2));return b;
    }
    private android.content.res.ColorStateList states(int disabled,int enabled){return new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{disabled,enabled});}
    private android.graphics.drawable.Drawable edgeOutline(boolean focused){GradientDrawable edge=new GradientDrawable();edge.setColor(android.graphics.Color.TRANSPARENT);edge.setCornerRadius(dp(8));if(focused)edge.setStroke(dp(2),accent);return edge;}
    private ImageButton iconButton(LinearLayout parent,String label,String icon,Runnable action){
        ImageButton button=new ImageButton(this);button.setContentDescription(label);button.setTooltipText(label);button.setImageDrawable(new ChatIcon(icon));button.setImageTintList(states(muted,accent));button.setPadding(dp(12),dp(12),dp(12),dp(12));
        android.util.TypedValue attr=new android.util.TypedValue();getTheme().resolveAttribute(android.R.attr.selectableItemBackground,attr,true);button.setBackgroundResource(attr.resourceId);
        button.setOnFocusChangeListener((view,focused)->view.setForeground(edgeOutline(focused)));button.setOnClickListener(v->action.run());parent.addView(button,new LinearLayout.LayoutParams(dp(48),dp(48)));return button;
    }
    private static final class ChatIcon extends android.graphics.drawable.Drawable {
        private android.content.res.ColorStateList tint;
        private final String kind;private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        ChatIcon(String kind){this.kind=kind;paint.setColor(android.graphics.Color.WHITE);}
        @Override public void draw(android.graphics.Canvas canvas){
            android.graphics.Rect b=getBounds();canvas.save();canvas.translate(b.left,b.top);canvas.scale(b.width()/24f,b.height()/24f);paint.setStrokeWidth(1.8f);paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);paint.setStyle(android.graphics.Paint.Style.STROKE);
            if(kind.equals("list")){canvas.drawLine(4,6,20,6,paint);canvas.drawLine(4,12,20,12,paint);canvas.drawLine(4,18,20,18,paint);}
            else if(kind.equals("back")){canvas.drawLine(4,12,20,12,paint);canvas.drawLine(4,12,11,5,paint);canvas.drawLine(4,12,11,19,paint);}
            else if(kind.equals("more")){paint.setStyle(android.graphics.Paint.Style.FILL);for(int y=5;y<=19;y+=7)canvas.drawCircle(12,y,1.5f,paint);}
            else if(kind.equals("plus")){canvas.drawLine(5,12,19,12,paint);canvas.drawLine(12,5,12,19,paint);}
            else if(kind.equals("send")){canvas.drawLine(12,19,12,5,paint);canvas.drawLine(6,11,12,5,paint);canvas.drawLine(12,5,18,11,paint);}
            else {paint.setStyle(android.graphics.Paint.Style.FILL);canvas.drawRoundRect(6,6,18,18,2,2,paint);}canvas.restore();
        }
        @Override public void setTintList(android.content.res.ColorStateList value){tint=value;onStateChange(getState());}
        @Override public boolean isStateful(){return true;}
        @Override protected boolean onStateChange(int[] state){if(tint!=null)paint.setColor(tint.getColorForState(state,tint.getDefaultColor()));invalidateSelf();return true;}
        @Override public void setAlpha(int value){paint.setAlpha(value);invalidateSelf();}
        @Override public void setColorFilter(android.graphics.ColorFilter value){paint.setColorFilter(value);invalidateSelf();}
        @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }
    private void removedSelection(){
        saveUi();
        if(!widgetComposer())getSharedPreferences("navigation",0).edit().remove("workspace").remove("session").apply();
        input=null;workspace="";session="";screen="home";render();toast("서버 목록에서 제거된 대화입니다");
    }
    private void watchShared(){
        boolean visible=resumed&&service!=null&&service.sharedPhone!=null&&screen.equals("chat");
        sharedFeed.watch(visible?service.sharedPhone:null,visible?session:"");
    }
    private void readCatalog(JSONObject cfg, View anchor, java.util.function.Consumer<SharedCatalog> show){
        SharedPhone phone=service.sharedPhone;
        new Thread(()->{
            SharedCatalog result=null;
            try{result=phone.visibleCatalog(cfg);}catch(Exception unavailable){}
            final SharedCatalog catalog=result;
            runOnUiThread(()->{
                if(!isDestroyed()&&!isFinishing()&&service!=null&&anchor.isAttachedToWindow())show.accept(catalog);
            });
        },"thread-list").start();
    }
    private void workspaceRow(LinearLayout rows,String name,Runnable open,Runnable remove){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);rows.addView(row);
        Button entry=button(row,name,open);
        android.util.TypedValue ripple=new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true);
        entry.setBackgroundResource(ripple.resourceId);entry.setBackgroundTintList(null);
        entry.setTextColor(ink);entry.setTextSize(17);entry.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        entry.setPadding(dp(12),dp(8),dp(8),dp(8));entry.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        deletionMenu(entry,"쓰레드 삭제",remove);
    }
    private void deletionMenu(View anchor,String label,Runnable remove){
        Runnable show=()->{
            PopupMenu popup=new PopupMenu(this,anchor);
            popup.getMenu().add(label).setOnMenuItemClickListener(item->{remove.run();return true;});
            popup.show();
        };
        anchor.setOnLongClickListener(v->{show.run();return true;});
        anchor.setOnContextClickListener(v->{show.run();return true;});
    }
    private void workspaceRows(LinearLayout rows,Button create){
        JSONObject cfg=service.sharedPhone.config.read();
        create.setEnabled(false);
        if(cfg==null){rows.addView(text("설정에서 웹 서버에 연결해 주세요",16));return;}
        rows.addView(text("쓰레드 목록을 불러오는 중…",16));
        pollWorkspaceRows(rows,create,cfg,null);
    }
    private void pollWorkspaceRows(LinearLayout rows,Button create,JSONObject cfg,String previous){
        readCatalog(cfg,rows,catalog->{
            if(!resumed)return;
            StringBuilder key=new StringBuilder();
            if(catalog==null)key.append("offline");
            else for(SharedCatalog.Space space:catalog.spaces.values()){
                key.append(space.record.toString());
                for(JSONObject chat:space.chats)key.append(chat.optString("id"));
            }
            String current=key.toString();
            create.setEnabled(catalog!=null);
            if(!current.equals(previous)){
                rows.removeAllViews();
                if(catalog==null)rows.addView(text("서버에 연결할 수 없습니다. 연결되면 목록을 다시 불러옵니다.",16));
                else if(catalog.spaces.isEmpty())rows.addView(text("아직 쓰레드가 없습니다",17));
                else for(SharedCatalog.Space space:catalog.spaces.values()){
                    String name=space.record.optString("title");
                    workspaceRow(rows,name,()->{
                        try{openWebWorkspace(cfg,space.record,service.sharedPhone.preferredChat(cfg,space));}
                        catch(Exception e){toast("쓰레드를 열지 못했습니다");}
                    },()->confirmRemoval(cfg,space.id,name));
                }
            }
            rows.postDelayed(()->{
                if(resumed&&rows.isAttachedToWindow()&&service!=null)pollWorkspaceRows(rows,create,cfg,current);
            },3000);
        });
    }
    private void openWebWorkspace(JSONObject cfg,JSONObject space,JSONObject chat){
        final String[] local={null};
        final View source=root;
        service.submit(()->{
            if(chat!=null){local[0]=service.sharedPhone.selectChatById(cfg,chat.getString("id"));return;}
            SharedCatalog.Space current=service.sharedPhone.visibleCatalog(cfg).spaces.get(space.getString("id"));
            if(current==null)throw new java.io.IOException("공유 쓰레드 없음");
            if(!current.chats.isEmpty()){local[0]=service.sharedPhone.selectChat(cfg,current.record,current.chats.get(0));return;}
            local[0]=service.sharedPhone.workspaceForSettings(cfg.getString("origin"),current.id);
        },error->{
            if(isDestroyed()||isFinishing()||!resumed||root!=source)return;
            if(error!=null)toast("쓰레드를 열지 못했습니다");else openWorkspace(local[0]);
        });
    }
    private void render(){
        showWidgetWorkspaces=null;
        watchShared();
        if(service!=null)service.visible(this,workspace,session,resumed&&screen.equals("chat"));
        for(MarkdownView view:markdownViews.values())view.release();markdownViews.clear();
        if(approvalDialog!=null){approvalDialog.dismiss();approvalDialog=null;}
        settingsAccountRow=null;settingsBackgroundRow=null;
        input=null;attachmentRows=null;shownAttachments="";suggestions=null;messages=null;status=null;accountView=null;modelView=null;scroll=null;shownItems="";shownQuestion="";
        root=column();root.setBackgroundColor(bg);
        if(floatingChat()){
            GradientDrawable panel=new GradientDrawable();panel.setColor(bg);panel.setCornerRadius(dp(20));root.setBackground(panel);root.setClipToOutline(true);
            getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);getWindow().setDimAmount(0.10f);
            android.util.DisplayMetrics metrics=getResources().getDisplayMetrics();
            getWindow().setLayout(Math.min(metrics.widthPixels-dp(24),dp(600)),Math.round(metrics.heightPixels*0.82f));
            getWindow().setGravity(Gravity.CENTER);
        }
        if(widgetComposer()){
            root.setBackgroundColor(android.graphics.Color.TRANSPARENT);
            getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            getWindow().setLayout(-1,-1);getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);getWindow().setDimAmount(0.12f);
        }
        root.setFocusableInTouchMode(true);root.requestFocus();
        root.setOnApplyWindowInsetsListener((view,insets)->{
            if(Build.VERSION.SDK_INT>=30){android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());root.setPadding(bars.left,bars.top,bars.right,bars.bottom);}
            else root.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets;
        });
        setContentView(root);
        if(floatingChat()){
            LinearLayout bar=new LinearLayout(this);bar.setPadding(dp(12),0,dp(8),0);bar.setGravity(Gravity.CENTER_VERTICAL);root.addView(bar);
            TextView label=text("Android Agent",14);bar.addView(label,new LinearLayout.LayoutParams(0,-2,1));
            Button fold=button(bar,"접기",this::collapseChat);fold.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
            Button close=button(bar,"끄기",()->{if(service!=null)service.floating.enabled(false);collapseChat();});close.setContentDescription("대화창과 플로팅 버튼 끄기");close.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        }
        if(widgetComposer()){View spacer=new View(this);root.addView(spacer,new LinearLayout.LayoutParams(-1,0,1));spacer.setOnClickListener(v->collapseChat());}
        body=column();int gutter=getResources().getConfiguration().screenWidthDp>=600?48:16;body.setPadding(dp(gutter),dp(8),dp(gutter),dp(8));root.addView(body,widgetComposer()?new LinearLayout.LayoutParams(-1,screen.equals("chat")?-2:Math.round(getResources().getDisplayMetrics().heightPixels*0.65f)):new LinearLayout.LayoutParams(-1,0,1));
        TextView widgetHeading=null;
        ImageButton widgetBack=null;
        if(widgetComposer()){
            GradientDrawable panel=new GradientDrawable();panel.setColor(bg);panel.setCornerRadii(new float[]{dp(20),dp(20),dp(20),dp(20),0,0,0,0});body.setBackground(panel);
            LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);body.addView(header);
            if(screen.equals("widgetPicker")){
                widgetBack=iconButton(header,"작업공간 목록으로 돌아가기","back",this::onBackPressed);
                widgetBack.setVisibility(widgetPickerSpace==null?View.GONE:View.VISIBLE);
            }
            widgetHeading=text(screen.equals("settings")?"설정":screen.equals("chat")?"메시지 작성":widgetPickerSpace==null?"작업공간 선택":"대화 선택",17);
            widgetHeading.setAccessibilityHeading(true);
            header.addView(widgetHeading,new LinearLayout.LayoutParams(0,-2,1));
            Button cancel=button(header,"취소",this::collapseChat);cancel.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        }
        if(service==null){body.addView(text("연결 준비 중…",17));return;}
        if(service.store==null){body.addView(text(service.error,17));return;}
        if(widgetComposer()&&screen.equals("widgetPicker")){widgetPicker(widgetHeading,widgetBack);return;}
        try {if(screen.equals("settings"))settings();else if(screen.equals("chat")&&!workspace.isEmpty())chat();else home();}
        catch(Exception e){body.addView(text("화면을 불러오지 못했습니다. 목록으로 돌아가 다시 열어 주세요.",17));button(body,"쓰레드 목록",()->{screen="home";render();});}
    }
    private View dialogContent(View content){LinearLayout form=column();form.setPadding(dp(24),dp(8),dp(24),dp(8));form.addView(content,new LinearLayout.LayoutParams(-1,-2));return form;}
    private void latestMessages(boolean animate){
        final ScrollView current=scroll;if(current==null)return;
        Runnable move=()->{if(current!=scroll||current.getChildCount()==0||isDestroyed())return;int y=Math.max(0,current.getChildAt(0).getHeight()-current.getHeight()+current.getPaddingBottom());
            if(animate&&android.animation.ValueAnimator.areAnimatorsEnabled())current.smoothScrollTo(0,y);else current.scrollTo(0,y);
        };
        if(current.isLayoutRequested()||(current.getChildCount()>0&&current.getChildAt(0).isLayoutRequested())){
            current.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener(){public void onGlobalLayout(){if(current.getViewTreeObserver().isAlive())current.getViewTreeObserver().removeOnGlobalLayoutListener(this);move.run();}});
        }else current.post(move);
    }
    private void home()throws Exception{
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);body.addView(header);
        header.addView(text("쓰레드",26),new LinearLayout.LayoutParams(0,-2,1));
        Button settingsButton=button(header,"설정",this::openSettings);
        settingsButton.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        Button create=button(body,"＋ 새 쓰레드",()->{
            JSONObject cfg=service.sharedPhone.config.read();if(cfg==null)return;
            String space=java.util.UUID.randomUUID().toString(),chat=java.util.UUID.randomUUID().toString();
            EditText name=new EditText(this);name.setHint("쓰레드 이름");name.setContentDescription("쓰레드 이름");name.setTypeface(regular);name.setTextSize(17);name.setPadding(0,dp(12),0,dp(12));name.setSingleLine(true);name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("새로운 쓰레드").setView(dialogContent(name)).setNegativeButton("취소",null).setPositiveButton("만들기",null).create();
            dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->{String value=name.getText().toString().trim();if(value.isEmpty()){name.setError("이름을 입력해 주세요");return;}
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                service.submit(()->service.sharedPhone.createWorkspace(cfg,value,space,chat),e->{
                    if(e!=null){name.setError("쓰레드 생성 실패 · 서버 연결을 확인해 주세요");dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);return;}
                    dialog.dismiss();
                    final String[] owner={null};
                    service.submit(()->owner[0]=service.sharedPhone.selectChatById(cfg,chat),openError->{
                        if(!resumed||!screen.equals("home"))return;
                        if(openError==null)openWorkspace(owner[0]);else{render();toast("쓰레드를 만들었습니다. 폰 로그인을 확인한 후 열어 주세요");}
                    });
                });
            }));dialog.show();
        });
        ScrollView list=new ScrollView(this);LinearLayout rows=column();list.addView(rows);body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        create.setBackgroundTintList(states(surface,accent));create.setTextColor(states(muted,onAccent));
        list.setPadding(0,dp(12),0,0);list.setClipToPadding(false);
        workspaceRows(rows,create);
    }
    private void deleteWorkspace(String id){
        try{
            JSONObject cfg=service.sharedPhone.connected();
            confirmRemoval(cfg,service.sharedPhone.sharedSpace(cfg,id),service.store.get(id).getString("name"));
        }catch(Exception e){toast("서버 연결을 확인해 주세요");}
    }
    private void confirmRemoval(JSONObject cfg,String id,String title){
        new AlertDialog.Builder(this).setTitle("“"+title+"” 삭제")
            .setMessage("웹과 폰의 목록에서 쓰레드와 대화를 제거합니다. 작업 파일과 실행 기록은 보관됩니다.")
            .setNegativeButton("취소",null).setPositiveButton("삭제",(d,n)->removeWorkspace(id,cfg)).show();
    }
    private void confirmChatDeletion(){
        final String selected=session;
        final JSONObject cfg=service.sharedPhone.config.read();
        final String chat=service.sharedPhone.linkedChat(cfg,selected);
        if(chat.isEmpty()){toast("삭제할 대화를 열어 주세요");return;}
        confirmChatDeletion(cfg,chat,"현재 대화");
    }
    private void confirmChatDeletion(JSONObject cfg,String chat,String title){
        new AlertDialog.Builder(this).setTitle("“"+title+"” 삭제")
            .setMessage("웹과 폰에서 이 대화의 공유 기록을 삭제합니다. 쓰레드의 다른 대화와 파일은 유지됩니다.")
            .setNegativeButton("취소",null).setPositiveButton("삭제",(d,n)->service.submit(()->service.sharedPhone.deleteChat(cfg,chat),error->{
                if(isFinishing()||isDestroyed())return;
                if(error!=null){deleteFailure(error);return;}
                if(screen.equals("chat")&&chat.equals(service.sharedPhone.linkedChat(cfg,session)))removedSelection();
            })).show();
    }
    private void deleteFailure(Exception e){
        String reason=e.getMessage();
        toast("WORKSPACE_BUSY".equals(reason)||"공유 서버 응답 409".equals(reason)?"진행 중인 작업을 먼저 확인해 주세요":"삭제를 완료하지 못했습니다. 연결을 확인하고 다시 시도해 주세요");
    }
    private void removeWorkspace(String id,JSONObject cfg){
        saveUi();
        service.submit(()->service.sharedPhone.removeSpace(cfg,id),error->{
            if(error!=null){deleteFailure(error);return;}
            if(id.equals(service.sharedPhone.sharedSpace(cfg,workspace))){ui.removeCallbacks(persistDraft);input=null;workspace="";session="";screen="home";}
            SharedPreferences nav=getSharedPreferences("navigation",0);
            if(id.equals(service.sharedPhone.sharedSpace(cfg,nav.getString("workspace","")))){
                navigationRevision=nav.getLong("revision",0)+1;
                nav.edit().remove("workspace").remove("session").putLong("revision",navigationRevision).apply();
            }
            if(screen.equals("home"))render();
            toast("쓰레드를 삭제했습니다");
        });
    }
    private String modelLabel(){
        try{JSONObject w=service.store.get(workspace);String model=w.optString("model"),effort=w.optString("effort");return (model.isEmpty()?"Codex 기본 모델":model)+" · "+(effort.isEmpty()?"기본 강도":effort);}
        catch(Exception e){return "모델 설정";}
    }
    private void chooseModel(){
        final String owner=workspace;final JSONArray[] catalog={null};toast("모델 목록을 불러오는 중");
        service.submit(()->catalog[0]=service.models(),e->{
            if(e!=null){toast("모델 목록을 불러오지 못했습니다. 연결을 확인해 주세요");return;}
            if(!owner.equals(workspace)||!screen.equals("chat")||isFinishing()||isDestroyed())return;
            try{
                JSONArray list=catalog[0];String[] labels=new String[list.length()+1];labels[0]="Codex 기본 모델 · 기본 추론 강도";
                String selected=service.store.get(owner).optString("model");int checked=selected.isEmpty()?0:-1;
                for(int i=0;i<list.length();i++){JSONObject item=list.getJSONObject(i);String id=item.getString("model");labels[i+1]=item.optString("displayName",id)+(item.optBoolean("isDefault")?" · 기본":"");if(id.equals(selected))checked=i+1;}
                new AlertDialog.Builder(this).setTitle("이 쓰레드의 모델").setSingleChoiceItems(labels,checked,(dialog,n)->{
                    dialog.dismiss();if(n==0){saveModel(owner,"","");return;}
                    try{chooseEffort(owner,list.getJSONObject(n-1));}catch(Exception ex){toast("모델 설정을 읽지 못했습니다");}
                }).setNegativeButton("취소",null).show();
            }catch(Exception ex){toast("쓰레드를 찾지 못했습니다");}
        });
    }
    private void chooseEffort(String owner,JSONObject model)throws Exception{
        final String id=model.getString("model");JSONArray efforts=model.optJSONArray("supportedReasoningEfforts");
        if(efforts==null||efforts.length()==0){toast("이 모델의 추론 설정을 확인할 수 없습니다");return;}
        String[] labels=new String[efforts.length()+1],values=new String[efforts.length()+1];values[0]="";labels[0]="모델 기본값 · "+model.optString("defaultReasoningEffort");
        JSONObject w=service.store.get(owner);String selected=id.equals(w.optString("model"))?w.optString("effort"):"";int checked=0;
        for(int i=0;i<efforts.length();i++){values[i+1]=efforts.getJSONObject(i).getString("reasoningEffort");labels[i+1]=values[i+1];if(selected.equals(values[i+1]))checked=i+1;}
        new AlertDialog.Builder(this).setTitle("추론 강도 · "+model.optString("displayName",id)).setSingleChoiceItems(labels,checked,(dialog,n)->{dialog.dismiss();saveModel(owner,id,values[n]);}).setNegativeButton("취소",null).show();
    }
    private void saveModel(String owner,String model,String effort){
        service.submit(()->service.setModel(owner,model,effort),e->{if(e!=null){toast("설정하지 못했습니다. 모델 목록을 다시 확인해 주세요");return;}toast("이 쓰레드의 다음 메시지부터 적용됩니다");if(this instanceof SharedSettingsActivity)finish();else refresh();});
    }
    private void completeCommand(){
        if(suggestions==null||input==null)return;
        suggestions.removeAllViews();String value=input.getText().toString();
        if(value.startsWith("/")){
            String[] commands={"/new","/resume","/model","/permissions","/compact","/delete","/status","/help"},labels={"새 대화 시작","이전 대화 이어가기","모델·추론 강도 선택","셸 승인 방식 선택","이 기기의 대화 문맥 압축","현재 대화 삭제","대화 상태","명령 목록"};
            for(int i=0;i<commands.length;i++){final String command=commands[i];if(command.startsWith(value)&&!command.equals(value)){
                Button choice=button(suggestions,command+"  ·  "+labels[i],()->{input.setText(command);input.setSelection(command.length());input.requestFocus();});choice.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            }}
        }
        suggestions.setVisibility(suggestions.getChildCount()==0?View.GONE:View.VISIBLE);
    }
    private void widgetPicker(TextView heading,ImageButton back){
        ScrollView list=new ScrollView(this);
        LinearLayout rows=column();list.addView(rows);body.addView(list);
        JSONObject cfg=service.sharedPhone.config.read();
        if(cfg==null){rows.addView(text("기기 설정에서 먼저 공유 서버에 연결해 주세요.",16));return;}
        rows.addView(text("대화 목록을 불러오는 중…",16));
        readCatalog(cfg,rows,catalog->{
            rows.removeAllViews();
            if(catalog==null){
                rows.addView(text("대화 목록을 불러오지 못했습니다.",16));
                button(rows,"다시 시도",this::render);return;
            }
            // Re-check a saved widget against the fresh list after a cache miss.
            if(!widgetAction.equals("select")&&!WidgetState.selected(this,widgetId).isEmpty()){
                String saved=WidgetState.selected(this,widgetId);
                try{
                    String target=WidgetState.session(this,widgetId,service.store.get(saved));
                    if(service.sharedPhone.knownSelection(saved,target)){
                        widgetPrepared=false;prepareWidget();if(!isFinishing()){render();if(!session.isEmpty())loadSession();}return;
                    }
                }catch(Exception missing){/* The saved conversation is no longer available. */}
            }
            ScrollView chatList=new ScrollView(this);
            LinearLayout chatRows=column();
            chatList.addView(chatRows);body.addView(chatList);
            showWidgetWorkspaces=()->{
                widgetPickerSpace=null;
                heading.setText("작업공간 선택");back.setVisibility(View.GONE);
                chatList.setVisibility(View.GONE);list.setVisibility(View.VISIBLE);
            };
            java.util.function.Consumer<SharedCatalog.Space> showChats=space->{
                widgetPickerSpace=space.id;
                heading.setText(space.record.optString("title")+" · 대화 선택");back.setVisibility(View.VISIBLE);
                list.setVisibility(View.GONE);chatRows.removeAllViews();
                for(JSONObject chat:space.chats){
                    widgetPickerRow(chatRows,SharedCatalog.chatTitle(chat),()->chooseWidgetChat(cfg,space,chat));
                }
                if(space.chats.isEmpty())chatRows.addView(text("대화가 없습니다.",16));
                chatList.setVisibility(View.VISIBLE);chatList.scrollTo(0,0);
            };
            for(SharedCatalog.Space space:catalog.spaces.values()){
                widgetPickerRow(rows,space.record.optString("title"),()->{
                    if(widgetAction.equals("new"))chooseWidgetChat(cfg,space,null);
                    else showChats.accept(space);
                });
            }
            if(catalog.spaces.isEmpty())rows.addView(text("작업공간이 없습니다.",16));
            SharedCatalog.Space restored=catalog.spaces.get(widgetPickerSpace);
            if(restored!=null&&!widgetAction.equals("new"))showChats.accept(restored);
            else showWidgetWorkspaces.run();
        });
    }
    private void widgetPickerRow(LinearLayout rows,String title,Runnable action){
        Button row=button(rows,title,action);
        row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        row.setMaxLines(2);row.setEllipsize(android.text.TextUtils.TruncateAt.END);
    }
    private void chooseWidgetChat(JSONObject cfg,SharedCatalog.Space space,JSONObject chat){
        if(pendingWidgetChoice!=null)return;
        Object choice=new Object();
        pendingWidgetChoice=choice;
        Intent entry=getIntent();
        final String[] target=new String[2];
        service.submit(()->{
            service.sharedPhone.requireCurrentLink(cfg);
            if(chat==null){
                target[0]=service.sharedPhone.workspaceForSettings(cfg.getString("origin"),space.id);
                target[1]=service.newSession(target[0]);return;
            }
            target[0]=service.sharedPhone.selectChatById(cfg,chat.getString("id"));
            target[1]=service.store.get(target[0]).getString("activeSession");
            if(!chat.getString("id").equals(service.sharedPhone.linkedChat(cfg,target[1]))||
                !space.id.equals(service.sharedPhone.sharedSpace(cfg,target[0])))throw new java.io.IOException("대화 선택 변경");
        },error->{
            if(pendingWidgetChoice!=choice)return;
            pendingWidgetChoice=null;
            if(isFinishing()||isDestroyed()||getIntent()!=entry||!ChatWidget.valid(this,widgetId))return;
            try{service.sharedPhone.requireCurrentLink(cfg);}
            catch(Exception changed){toast("공유 서버 연결이 바뀌었습니다.");render();return;}
            if(error!=null){toast("대화를 열 수 없습니다. 목록을 다시 확인해 주세요.");render();return;}
            if(chat==null)widgetAction="compose";
            openWidgetSession(target[0],target[1]);
        });
    }
    private void openWidgetSession(String owner,String target){
        workspace=owner;session=target;
        WidgetState.select(this,widgetId,owner,target);service.changed();service.sharedPhone.refreshWidgetHistory();
        if(widgetAction.equals("select")){finish();return;}
        openWidgetChat(target);finish();
    }
    private void openWorkspace(String id){
        if(widgetComposer()){
            if(!ChatWidget.valid(this,widgetId)){finish();return;}
            try{openWidgetSession(id,service.store.get(id).getString("activeSession"));}
            catch(Exception e){toast("대화를 열 수 없습니다.");}
            return;
        }
        saveUi();try{workspace=id;session=service.store.get(id).getString("activeSession");if(!service.sharedPhone.knownSelection(id,session))session="";screen="chat";rememberLocation();if(!session.isEmpty())service.dismissNotice(session);render();
            if(!session.isEmpty())loadSession();
        }catch(Exception e){toast("쓰레드를 열지 못했습니다");}
    }
    private void loadSession(){final String target=session;service.submit(()->service.loadSession(target),e->{if(e!=null)toast("대화 기록을 불러오지 못했습니다");refresh();});}
    private void newSession(){
        saveUi();final String owner=workspace;if(!creatingSessions.add(owner))return;
        String[] created={null};Intent entry=getIntent();
        service.submit(()->created[0]=service.newSession(owner),e->{
            creatingSessions.remove(owner);
            if(isFinishing()||isDestroyed()||getIntent()!=entry||!owner.equals(workspace))return;
            if(e!=null){toast("새 대화를 만들지 못했습니다");return;}
            if(widgetComposer()&&ChatWidget.valid(this,widgetId))openWidgetSession(owner,created[0]);
            else if(!widgetComposer())openWorkspace(owner);
        });
    }
    private void resume(){
        saveUi();
        try{
            String owner=workspace;
            JSONObject cfg=service.sharedPhone.config.read();
            LinearLayout rows=column();ScrollView list=new ScrollView(this);list.addView(rows);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("이전 대화 이어가기")
                .setView(dialogContent(list)).setNegativeButton("닫기",null).show();
            if(cfg==null)return;
            String spaceId=service.sharedPhone.sharedSpace(cfg,owner);
            readCatalog(cfg,rows,catalog->{
                if(!dialog.isShowing())return;
                if(catalog==null){toast("웹 대화 목록을 불러오지 못했습니다");return;}
                SharedCatalog.Space space=catalog.spaces.get(spaceId);
                if(space==null)return;
                for(JSONObject chat:space.chats){
                    String id=chat.optString("id"),title=chat.isNull("firstPrompt")?chat.optString("title"):chat.optString("firstPrompt");
                    String label=title+(id.equals(service.sharedPhone.linkedChat(cfg,session))?" · 현재":"");
                    LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);rows.addView(row);
                    Button open=button(row,label,()->{dialog.dismiss();openWebWorkspace(cfg,space.record,chat);});
                    open.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);open.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
                    deletionMenu(open,"대화 삭제",()->{dialog.dismiss();confirmChatDeletion(cfg,id,title);});
                }
            });
        }catch(Exception e){toast("대화 목록을 불러오지 못했습니다");}
    }
    private boolean reviewOnly(){return this instanceof SharedSettingsActivity&&getIntent().getBooleanExtra("reviewOnly",false);}
    private void reviewRequests(){
        if(service==null||requestRows==null||!screen.equals("chat"))return;
        try{
            JSONArray requests=service.pending(workspace,session);String stamp=requests.toString();
            if(!stamp.equals(shownRequests)){
                requestRows.removeAllViews();
                for(int i=0;i<requests.length();i++){
                    JSONObject row=requests.getJSONObject(i);String token=row.getString("requestId");
                    button(requestRows,WidgetRequests.label(row)+" · 확인",()->showExecution(token));
                }shownRequests=stamp;
            }
            AgentService.Question q=service.question(session);
            status.setText(q==null&&requests.length()==0?"대기 중인 요청이 없습니다.":"이 휴대폰에서 확인할 요청이 있습니다.");
            if(q==null&&approvalDialog!=null){approvalDialog.dismiss();approvalDialog=null;}
            if(q!=null&&!q.key.equals(shownQuestion)){shownQuestion=q.key;showQuestion(q);}
        }catch(Exception error){status.setText("요청을 확인하지 못했습니다.");}
    }
    private void chat()throws Exception{
        if(reviewOnly()){
            button(body,"← 대화로 돌아가기",this::finish);body.addView(text("승인 또는 질문 확인",22));
            status=text("",16);body.addView(status);requestRows=column();body.addView(requestRows);shownRequests="";reviewRequests();return;
        }
        LinearLayout toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);body.addView(toolbar);
        iconButton(toolbar,"쓰레드 목록","list",()->{saveUi();screen="home";render();});
        TextView title=text(service.store.get(workspace).getString("name"),18);title.setTypeface(semibold);title.setSingleLine(true);title.setEllipsize(android.text.TextUtils.TruncateAt.END);title.setPadding(dp(8),0,dp(8),0);LinearLayout heading=column();heading.addView(title);modelView=text(modelLabel(),13);modelView.setTextColor(muted);modelView.setPadding(dp(8),0,dp(8),0);modelView.setSingleLine(true);modelView.setEllipsize(android.text.TextUtils.TruncateAt.END);heading.addView(modelView);toolbar.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton menu=iconButton(toolbar,"대화 메뉴","more",()->{});
        menu.setOnClickListener(v->{
            PopupMenu popup=new PopupMenu(new android.view.ContextThemeWrapper(this,getResources().getIdentifier("AgentCompactMenu","style",getPackageName())),menu);
            popup.getMenu().add("새 대화").setOnMenuItemClickListener(item->{newSession();return true;});
            popup.getMenu().add("이전 대화").setOnMenuItemClickListener(item->{resume();return true;});
            popup.getMenu().add("모델 설정").setOnMenuItemClickListener(item->{chooseModel();return true;});
            popup.getMenu().add("현재 대화 삭제").setEnabled(!session.isEmpty()).setOnMenuItemClickListener(item->{confirmChatDeletion();return true;});
            popup.getMenu().add("쓰레드 삭제").setOnMenuItemClickListener(item->{deleteWorkspace(workspace);return true;});
            popup.getMenu().add("쓰레드 파일").setOnMenuItemClickListener(item->{fileUi.browse(workspace,"");return true;});
            popup.getMenu().add("설정").setOnMenuItemClickListener(item->{openSettings();return true;});
            popup.show();
        });
        if(widgetComposer())toolbar.setVisibility(View.GONE);
        if(session.isEmpty()){body.addView(text("아직 대화가 없습니다.",17));button(body,"새 대화 시작",this::newSession);}
        status=text("대화를 불러오는 중",14);status.setTextColor(muted);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(status);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        scroll.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            if(view==scroll&&oldBottom>oldTop&&bottom-top<oldBottom-oldTop&&input!=null&&input.hasFocus())latestMessages(true);
        });messages=column();scroll.addView(messages);body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));if(widgetComposer())scroll.setVisibility(View.GONE);
        suggestions=column();suggestions.setVisibility(View.GONE);
        ScrollView commandScroll=new ScrollView(this){protected void onMeasure(int width,int height){super.onMeasure(width,MeasureSpec.makeMeasureSpec(dp(144),MeasureSpec.AT_MOST));}};
        commandScroll.addView(suggestions);body.addView(commandScroll);
        requestRows=column();ScrollView requestScroll=new ScrollView(this){protected void onMeasure(int width,int height){super.onMeasure(width,View.MeasureSpec.makeMeasureSpec(dp(160),View.MeasureSpec.AT_MOST));}};requestScroll.addView(requestRows);body.addView(requestScroll);shownRequests="";
        attachmentRows=column();body.addView(attachmentRows);
        LinearLayout composer=new LinearLayout(this);composer.setGravity(Gravity.BOTTOM);
        GradientDrawable composerSurface=new GradientDrawable();composerSurface.setColor(surface);composerSurface.setCornerRadius(dp(26));
        composer.setBackground(composerSurface);composer.setPadding(dp(4),dp(4),dp(4),dp(4));body.addView(composer);
        iconButton(composer,"사진·파일 첨부","plus",()->fileUi.choose(workspace,session)).setEnabled(!session.isEmpty());
        input=new EditText(this);input.setEnabled(!session.isEmpty());input.setId(View.generateViewId());input.setContentDescription("메시지");
        input.setTextSize(17);input.setTypeface(regular);input.setTextColor(ink);input.setHintTextColor(muted);input.setHint("메시지를 입력하세요");
        input.setBackgroundColor(android.graphics.Color.TRANSPARENT);input.setMinHeight(dp(48));input.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        input.setPadding(dp(4),dp(8),dp(4),dp(8));input.setMinLines(1);input.setMaxLines(5);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8000)});composer.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        input.setOnClickListener(v->latestMessages(true));
        input.setOnFocusChangeListener((view,focused)->{
            composerSurface.setStroke(dp(1),focused?muted:android.graphics.Color.TRANSPARENT);
            if(focused)latestMessages(true);
        });
        restoring=true;JSONArray entries=service.store.get(workspace).getJSONArray("sessions");int position=0;
        for(int i=0;i<entries.length();i++)if(entries.getJSONObject(i).getString("id").equals(session)){input.setText(entries.getJSONObject(i).optString("draft"));position=entries.getJSONObject(i).optInt("scrollY");}
        draftBaseline=input.getText().toString();restoring=false;final int y=position;ScrollView current=scroll;current.post(()->{if(current==scroll)current.scrollTo(0,y);});
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){if(!restoring){completeCommand();ui.removeCallbacks(persistDraft);ui.postDelayed(persistDraft,400);}}public void afterTextChanged(Editable e){}});
        completeCommand();
        LinearLayout controls=new LinearLayout(this);LinearLayout.LayoutParams controlSpace=new LinearLayout.LayoutParams(-2,-2);controlSpace.setMarginStart(dp(2));composer.addView(controls,controlSpace);
        send=iconButton(controls,"보내기","send",this::send);
        stop=iconButton(controls,"응답 중단","stop",()->{final String target=session;JSONObject row=sharedFeed.transcript.latest;
            if(SharedTranscript.active(row)){service.submit(()->SharedPhone.api(service.sharedPhone.config.read(),"cancel",new JSONObject().put("chat",row.getString("chat")).put("id",row.getString("id"))),e->{if(e!=null)toast("중단 요청을 확인해 주세요");});return;}
            service.requestStop(target,e->{if(e!=null)toast("중단 요청에 실패했습니다");});});
        GradientDrawable sendSurface=new GradientDrawable();sendSurface.setCornerRadius(dp(24));sendSurface.setColor(states(surface,accent));send.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf((onAccent&0x00ffffff)|0x33000000),sendSurface,null));send.setImageTintList(states(muted,onAccent));refresh();
        if(widgetComposer()&&!session.isEmpty()&&widgetAction.equals("requests")){
            final EditText editor=input;editor.post(()->{if(input==editor&&!isFinishing()&&widgetAction.equals("requests")){widgetAction="reviewing";dismissComposerKeyboard();showWidgetRequests();}});
        }else if(widgetComposer()&&!session.isEmpty()&&widgetAction.equals("attach")){
            final EditText editor=input;editor.post(()->{if(input==editor&&!isFinishing()&&widgetAction.equals("attach")){widgetAction="compose";getIntent().putExtra("widgetAction","compose");composerFocused=true;fileUi.choose(workspace,session);}});
        }else if(widgetComposer()&&!session.isEmpty()&&!composerFocused){composerFocused=true;final EditText editor=input;editor.postDelayed(()->{if(input==editor&&!isFinishing()){editor.requestFocus();getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(editor,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);}},200);}

    }
    private void send(){if(sending)return;String value=input.getText().toString();if(value.trim().equals("/status")){JSONObject last=sharedFeed.transcript.latest;toast(last==null?"아직 요청이 없습니다.":"최근 요청 · "+SharedTranscript.state(last));input.setText("");return;}if(value.trim().equals("/help")){input.setText("/");input.setSelection(1);return;}if(value.trim().equals("/delete")){confirmChatDeletion();return;}if(value.trim().equals("/permissions")||value.trim().equals("/permission")){input.setText("");choosePolicy(workspace);return;}if(value.trim().equals("/new")){input.setText("");newSession();return;}if(value.trim().equals("/resume")){input.setText("");resume();return;}if(value.trim().equals("/model")){input.setText("");chooseModel();return;}if(value.trim().isEmpty()){try{if(service.store.attachments(workspace,session).length()==0)return;}catch(Exception e){return;}}
        final JSONArray submittedAttachments;try{submittedAttachments=service.store.attachments(workspace,session);}catch(Exception e){toast("첨부를 읽지 못했습니다");return;}
        if(value.trim().equals("/compact")&&submittedAttachments.length()>0){toast("문맥을 압축하려면 첨부를 먼저 빼 주세요");return;}
        final String target=session,owner=workspace;final EditText submittedInput=input;sending=true;send.setEnabled(false);service.submit(()->{service.sendMessage(owner,target,value,submittedAttachments);JSONObject w=service.store.get(owner);JSONArray entries=w.getJSONArray("sessions");for(int i=0;i<entries.length();i++){JSONObject entry=entries.getJSONObject(i);if(entry.getString("id").equals(target)&&entry.optString("draft").equals(value))service.store.saveUi(owner,target,"",entry.optInt("scrollY"));}},e->{sending=false;if(e!=null){toast("MODEL_UNAVAILABLE".equals(e.getMessage())||"EFFORT_UNAVAILABLE".equals(e.getMessage())?"/model에서 사용할 수 있는 모델·추론 강도를 다시 선택해 주세요":"전송 실패 · 연결 상태와 실행 중인 대화를 확인해 주세요");}else if(target.equals(session)&&input==submittedInput&&input.getText().toString().equals(value)){input.setText("");dismissComposerKeyboard();if(widgetComposer()){service.changed();saveUi();finish();}}refresh();});
    }
    private void dismissComposerKeyboard(){
        android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(keyboard!=null)keyboard.hideSoftInputFromWindow(input.getWindowToken(),0);
        input.clearFocus();root.setFocusableInTouchMode(true);root.requestFocus();
    }
    private void refresh(){
        if(isDestroyed())return;
        if(reviewOnly()){reviewRequests();return;}
        if(service==null)return;if(settingsAccountRow!=null)settingsRowText(settingsAccountRow,"계정",service.account);if(settingsBackgroundRow!=null)settingsRowText(settingsBackgroundRow,"백그라운드와 알림",service.backgroundRunning()?"에이전트 실행 중 · 배터리와 알림 설정":"에이전트 꺼짐 · 배터리와 알림 설정");if(accountView!=null)accountView.setText(service.account);if(!screen.equals("chat")||messages==null)return;
        try{
            service.visible(this,workspace,session,resumed&&screen.equals("chat"));
            if(modelView!=null)modelView.setText(modelLabel()+" · "+policyName(service.policy.mode(workspace)));
            JSONArray pending=service.pending(workspace,session);String requestStamp=pending.toString();
            if(requestRows!=null&&!requestStamp.equals(shownRequests)){requestRows.removeAllViews();for(int ri=0;ri<pending.length();ri++){JSONObject request=pending.getJSONObject(ri);String token=request.getString("requestId");button(requestRows,WidgetRequests.label(request)+" · 실행 요청 확인",()->showExecution(token));}shownRequests=requestStamp;}

            if(session.isEmpty()){send.setEnabled(false);stop.setVisibility(View.GONE);status.setVisibility(View.GONE);return;}
            refreshAttachments();
            JSONObject shared=sharedFeed.transcript.latest;boolean sharedBusy=SharedTranscript.active(shared);
            boolean busy=service.sessions.busy(session)||sharedBusy;send.setEnabled(!busy&&!sending&&!session.isEmpty());stop.setEnabled(busy);send.setVisibility(busy?View.GONE:View.VISIBLE);stop.setVisibility(busy?View.VISIBLE:View.GONE);
            String phase=service.sessions.status(session);status.setTextColor(phase.equals("failed")||phase.equals("error")||(phase.equals("disconnected")||phase.equals("unknown")||phase.equals("interrupted"))?errorColor:muted);status.setText(busy?(phase.equals("stopping")?"중단 중…":"응답 작성 중…"):(phase.equals("failed")||phase.equals("error")||(phase.equals("disconnected")||phase.equals("unknown")||phase.equals("interrupted"))?"중단되었거나 결과를 확인하지 못했습니다 · 기록을 확인한 뒤 다시 요청하세요":"메시지를 입력하세요"));
            if(!service.fileStatus(session).isEmpty())status.setText(service.fileStatus(session));
            boolean failed=phase.equals("failed")||phase.equals("error")||(phase.equals("disconnected")||phase.equals("unknown")||phase.equals("interrupted"));status.setVisibility(busy||failed?View.VISIBLE:View.GONE);
            if(sharedBusy){status.setText(SharedTranscript.state(shared));stop.setEnabled(!shared.optBoolean("stop")&&!"unknown".equals(shared.optString("state")));}
            if(sharedFeed.offline){status.setText("공유 대화 연결을 확인하고 있습니다");status.setVisibility(View.VISIBLE);}
            JSONArray items=sharedFeed.transcript.items(service.sessions.items(session));String stamp=items.toString();
            if(!widgetComposer()&&!stamp.equals(shownItems)){boolean bottom=scroll.getChildAt(0).getHeight()-scroll.getHeight()-scroll.getScrollY()<dp(80);messages.removeAllViews();
                messages.setGravity(items.length()==0?Gravity.CENTER:Gravity.TOP);
                if(items.length()==0){
                    TextView welcome=text("무엇을 도와드릴까요?",24);welcome.setGravity(Gravity.CENTER);messages.addView(welcome);
                }
                for(int i=0;i<items.length();i++)renderItem(messages,items.getJSONObject(i));
                shownItems=stamp;if(bottom)latestMessages(false);
            }
            AgentService.Question q=service.question(session);if(q==null&&approvalDialog!=null){approvalDialog.dismiss();approvalDialog=null;}if(q!=null&&!q.key.equals(shownQuestion)){shownQuestion=q.key;showQuestion(q);}
        }catch(Exception e){status.setText("대화 표시 오류 · 다시 열어 주세요");}
    }
    private void sharedAction(String action,JSONObject row){
        service.submit(()->SharedPhone.api(service.sharedPhone.config.read(),action,new JSONObject()
            .put("chat",row.getString("chat")).put("id",row.getString("id"))),e->{if(e!=null)toast("공유 요청의 현재 상태를 확인해 주세요");});
    }
    private final java.util.Set<String> openedSteps=new java.util.HashSet<>();
    private float chatScale(){return getSharedPreferences("appearance",0).getInt("chatSize",100)/100f;}
    private void renderItem(LinearLayout target,JSONObject item)throws Exception{
        String type=item.optString("type"),value="";
        if(type.equals("toolGroup")){
            JSONObject block=item.getJSONObject("block");String key=item.getString("id");
            LinearLayout group=column(),details=column();target.addView(group);
            Button toggle=button(group,"",()->{});toggle.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);toggle.setTextSize(15*chatScale());
            String summary=block.getString("summary");
            Runnable display=()->{
                boolean open=openedSteps.contains(key);details.setVisibility(open?View.VISIBLE:View.GONE);
                toggle.setText((open?"▾  ":"▸  ")+summary);
            };
            toggle.setOnClickListener(v->{if(!openedSteps.remove(key))openedSteps.add(key);display.run();});
            group.addView(details);JSONArray records=block.getJSONArray("steps");
            for(int j=0;j<records.length();j++){
                JSONObject r=records.getJSONObject(j);
                String phase=r.optString("state");
                switch(phase){
                    case "completed":case "succeeded":phase="완료";break;
                    case "returned":phase="반환";break;
                    case "inProgress":phase="실행 중";break;
                    case "started":phase="시작";break;
                    case "failed":phase="실패";break;
                    case "declined":phase="거절";break;
                }
                String heading=r.optString("label")+(phase.isEmpty()?"":" · "+phase);
                TextView line=text(heading+(r.optString("result").isEmpty()?"":"\n"+r.optString("result")),15);
                line.setTextSize(15*chatScale());line.setTextIsSelectable(true);details.addView(line);
            }
            if(block.optInt("shared")>0){
                StringBuilder files=new StringBuilder("작업 공간에 파일 "+block.optInt("shared")+"개 저장");
                JSONArray paths=block.optJSONArray("paths");
                for(int j=0;paths!=null&&j<paths.length();j++)files.append('\n').append(paths.getString(j));
                if(paths!=null&&block.optInt("shared")>paths.length())files.append("\n…");
                TextView line=text(files.toString(),15);line.setTextSize(15*chatScale());line.setTextIsSelectable(true);details.addView(line);
            }
            display.run();return;
        }
        if(type.equals("sharedStatus")){
            TextView label=text(item.optString("text"),13);label.setTextColor(muted);target.addView(label);
            JSONObject row=item.getJSONObject("turn");String state=row.optString("state");
            if("unknown".equals(state))button(target,"결과 확인 후 계속",()->new AlertDialog.Builder(this)
                .setMessage("실행 기기의 기록을 확인했나요? 결과 미상으로 남기고 다음 메시지를 보낼 수 있습니다.")
                .setPositiveButton("계속",(d,n)->sharedAction("acknowledge",row)).setNegativeButton("취소",null).show());
            if("phone_request".equals(state)||"notified".equals(state)){
                button(target,"폰에서 실행 허용",()->sharedAction("approve",row));
                button(target,"거절",()->sharedAction("decline",row));
            }
            String intent=row.optString("intentState");
            if("requested".equals(intent)||"notified".equals(intent))button(target,"앱 실행 요청 확인",()->{
                JSONObject cfg=service.sharedPhone.config.read();
                if(cfg!=null)SharedIntentReview.open(this,cfg,android.net.Uri.parse(cfg.optString("origin")+"/shared/intent-review").buildUpon()
                    .appendQueryParameter("chat",row.optString("chat")).appendQueryParameter("id",row.optString("id"))
                    .appendQueryParameter("request",row.optString("intentRequest")).build());
            });
            return;
        }
        if(type.equals("sharedFile")){
            final String owner=workspace,sid=session;JSONObject file=item.getJSONObject("file");
            Button attachment=button(target,new java.io.File(file.getString("path")).getName(),()->{
                final String[] path={null};service.submit(()->path[0]=service.sharedPhone.fetchFile(service.sharedPhone.config.read(),owner,file),e->{
                    if(!resumed||!screen.equals("chat")||!sid.equals(session))return;
                    if(e!=null)toast("파일 버전을 열지 못했습니다");else fileUi.actions(owner,path[0]);
                });
            });
            LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(-2,-2);layout.gravity=Gravity.END;
            attachment.setLayoutParams(layout);attachment.setContentDescription("보낸 첨부 파일 · "+file.getString("path"));
            return;
        }
        if(type.equals("localFile")){
            String owner=workspace,path=item.getJSONObject("file").getString("path");
            button(target,path,()->fileUi.actions(owner,path));return;
        }
        if(type.equals("fileError")){target.addView(text(item.optString("text"),14));return;}
        if(type.equals("agentMessage")){
            String id=item.getString("id");MarkdownView rendered=markdownViews.get(id);
            if(rendered==null){final String owner=workspace;rendered=new MarkdownView(this,url->fileUi.link(owner,"",url),()->scroll!=null&&scroll.getChildCount()>0&&scroll.getChildAt(0).getHeight()-scroll.getHeight()-scroll.getScrollY()<dp(80),()->latestMessages(false));rendered.textScale=chatScale();markdownViews.put(id,rendered);}
            target.addView(rendered,new LinearLayout.LayoutParams(-1,-2));rendered.setMarkdown(item.optString("text"));return;
        }
        if(!type.equals("userMessage"))return;
        JSONArray content=item.optJSONArray("content");
        if(content!=null)for(int j=0;j<content.length();j++)value+=content.getJSONObject(j).optString("text")+"\n";
        TextView message=text(value.trim(),17);message.setTextSize(17*chatScale());message.setTextIsSelectable(true);
        message.setLineHeight(Math.round(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,27*chatScale(),getResources().getDisplayMetrics())));
        boolean dark=(getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES;
        GradientDrawable shape=new GradientDrawable();shape.setColor(dark?0xff294838:0xffdcefe3);shape.setCornerRadius(dp(18));message.setBackground(shape);
        message.setPadding(dp(16),dp(12),dp(16),dp(12));message.setGravity(Gravity.START);message.setContentDescription("내 메시지 · "+value.trim());
        FrameLayout row=new FrameLayout(this){@Override protected void onMeasure(int widthSpec,int heightSpec){
            int width=View.MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight();
            message.setMaxWidth(Math.max(1,Math.round(width*0.86f)));super.onMeasure(widthSpec,heightSpec);
        }};
        FrameLayout.LayoutParams bubble=new FrameLayout.LayoutParams(-2,-2,Gravity.END);row.addView(message,bubble);
        LinearLayout.LayoutParams spacing=new LinearLayout.LayoutParams(-1,-2);spacing.topMargin=dp(8);spacing.bottomMargin=dp(12);target.addView(row,spacing);
    }
    private void refreshAttachments()throws Exception{
        if(attachmentRows==null)return;JSONArray files=service.store.attachments(workspace,session);String stamp=files.toString();if(stamp.equals(shownAttachments))return;shownAttachments=stamp;attachmentRows.removeAllViews();
        if(files.length()==0){attachmentRows.setVisibility(View.GONE);return;}attachmentRows.setVisibility(View.VISIBLE);
        HorizontalScrollView strip=new HorizontalScrollView(this);LinearLayout row=new LinearLayout(this);strip.addView(row);attachmentRows.addView(strip);
        final String owner=workspace,target=session;
        for(int i=0;i<files.length();i++){JSONObject file=files.getJSONObject(i);String path=file.getString("path");
            Button chip=button(row,path+" · "+FileUi.size(file.getLong("size")),()->fileUi.actions(owner,path));chip.setLayoutParams(new LinearLayout.LayoutParams(-2,dp(48)));chip.setMaxWidth(dp(220));chip.setSingleLine(true);chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
            Button remove=button(row,"×",()->{try{JSONArray current=service.store.attachments(owner,target),remaining=new JSONArray();for(int j=0;j<current.length();j++)if(!path.equals(current.getJSONObject(j).getString("path")))remaining.put(current.getJSONObject(j));service.store.attachments(owner,target,remaining);refresh();}catch(Exception e){toast("첨부를 제거하지 못했습니다");}});remove.setContentDescription(path+" 첨부 제거");remove.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48)));
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request>=20000){Bundle b=new Bundle();b.putInt("request",request);b.putInt("result",result);b.putParcelable("data",data);nativeResult(b);}fileUi.result(request,result,data);}
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){super.onRequestPermissionsResult(request,permissions,grants);if(request>=20000){Bundle b=new Bundle();b.putBoolean("permission",true);b.putInt("request",request);nativeResult(b);}}
    private void showQuestion(AgentService.Question q)throws Exception{
        if(q.feedback){
            TextView content=text(q.params.optString("reason")+"\n\n비공개 피드백 서버로 전송합니다. 새 접수에는 앱 버전·Android 버전이 포함됩니다. 대화·파일·로그는 자동 첨부하지 않습니다.",16);content.setTextIsSelectable(true);ScrollView view=new ScrollView(this);view.addView(content);
            approvalDialog=new AlertDialog.Builder(this).setTitle("피드백 보내기").setView(dialogContent(view)).setNegativeButton("취소",(d,n)->approval(q,"decline")).setPositiveButton("전송",(d,n)->approval(q,"accept")).setCancelable(false).create();approvalDialog.setOnDismissListener(d->approvalDialog=null);approvalDialog.show();return;
        }
        if(q.approval){
            String detail=q.params.optString("reason","이 작업을 실행할까요?")+"\n\n"+q.params.optString("command",q.params.optString("grantRoot","파일 변경"))+"\n\n작업 위치: "+q.params.optString("cwd","")+"\n"+q.params.optString("changesPreview","");
            TextView content=text(detail,16);content.setTextIsSelectable(true);ScrollView view=new ScrollView(this);view.addView(content);
            AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("작업 실행 확인").setView(dialogContent(view)).setNegativeButton("거절",(d,n)->approval(q,"decline")).setCancelable(false);
            JSONArray choices=q.params.optJSONArray("availableDecisions");boolean accept=choices==null; if(choices!=null)for(int i=0;i<choices.length();i++)if("accept".equals(choices.optString(i)))accept=true;
            if(accept)dialog.setPositiveButton("이번 작업 허용",(d,n)->approval(q,"accept"));
            if(choices!=null)for(int i=0;i<choices.length();i++)if("acceptForSession".equals(choices.optString(i)))dialog.setNeutralButton("이 Codex 대화 동안 허용",(d,n)->approval(q,"acceptForSession"));approvalDialog=dialog.create();approvalDialog.setOnDismissListener(d->approvalDialog=null);approvalDialog.show();return;
        }
        LinearLayout fields=column();JSONArray questions=q.params.getJSONArray("questions");EditText[] answers=new EditText[questions.length()];
        for(int i=0;i<answers.length;i++){JSONObject item=questions.getJSONObject(i);fields.addView(text(item.optString("question"),17));JSONArray options=item.optJSONArray("options");if(options!=null){String choices="";for(int j=0;j<options.length();j++)choices+=options.getJSONObject(j).optString("label")+"  ";fields.addView(text(choices,14));}answers[i]=new EditText(this);answers[i].setHint("답변");fields.addView(answers[i]);}
        ScrollView form=new ScrollView(this);form.addView(fields);new AlertDialog.Builder(this).setTitle("입력이 필요합니다").setView(dialogContent(form)).setPositiveButton("전달",(d,n)->{try{JSONObject out=new JSONObject();for(int i=0;i<answers.length;i++)out.put(questions.getJSONObject(i).getString("id"),new JSONObject().put("answers",new JSONArray().put(answers[i].getText().toString())));service.answer(q,new JSONObject().put("answers",out));}catch(Exception e){toast("답변 전달 실패");}}).setNegativeButton("취소",(d,n)->{try{service.answer(q,new JSONObject().put("answers",new JSONObject()));}catch(Exception ignored){}}).setCancelable(false).show();
    }
    private void approval(AgentService.Question q,String decision){try{service.answer(q,new JSONObject().put("decision",decision));}catch(Exception e){toast("응답을 전달하지 못했습니다");}}
    private void openSettings(){saveUi();settingsReturn=screen.equals("chat")?"chat":"home";settingsPage="";screen="settings";render();}
    private void settingsBack(){if(this instanceof SharedSettingsActivity&&getIntent().getBooleanExtra("deviceLeaf",false)){finish();return;}if(!settingsPage.isEmpty())settingsPage="";else screen=settingsReturn.equals("chat")&&!workspace.isEmpty()?"chat":"home";render();}
    private void settingsSection(String label){TextView title=text(label,14);title.setTextColor(muted);title.setTypeface(medium);title.setPadding(0,dp(24),0,dp(8));title.setAccessibilityHeading(true);body.addView(title);}
    private void settingsRowText(Button row,String title,String summary){
        if(row.getText().toString().equals(title+"\n"+summary))return;
        android.text.SpannableString label=new android.text.SpannableString(title+"\n"+summary);int start=title.length()+1;
        label.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),0,title.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new android.text.style.RelativeSizeSpan(14f/17f),start,label.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new android.text.style.ForegroundColorSpan(muted),start,label.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);row.setText(label);
    }
    private Button settingsRow(String page,String title,String summary){
        Button row=button(body,"",()->{settingsPage=page;render();});row.setTextSize(17);row.setTypeface(regular);row.setTextColor(ink);row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);row.setPadding(dp(16),dp(16),dp(16),dp(16));row.setMinHeight(dp(80));row.setSingleLine(false);row.setLineSpacing(0,1.2f);
        LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(-1,-2);space.bottomMargin=dp(8);row.setLayoutParams(space);settingsRowText(row,title,summary);return row;
    }
    private String settingsTitle(){switch(settingsPage){case "account":return "계정";case "background":return "백그라운드와 알림";case "web":case "feedback":case "skills":settingsPage="servers";case "servers":return "서버 연결";case "credentials":return "인증정보";case "about":return "앱 정보와 업데이트";case "permissions":return "쓰레드 승인 방식";default:settingsPage="";return "설정";}}
    private void settings(){
        String title=settingsTitle();
        Button back=button(body,settingsPage.isEmpty()?(settingsReturn.equals("chat")?"대화로 돌아가기":"쓰레드 목록으로 돌아가기"):"설정으로 돌아가기",this::settingsBack);back.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        TextView heading=text(title,26);heading.setAccessibilityHeading(true);heading.setPadding(0,dp(12),0,dp(16));body.addView(heading);
        LinearLayout content=column();ScrollView settingsScroll=new ScrollView(this);settingsScroll.setFillViewport(true);settingsScroll.addView(content);body.addView(settingsScroll,new LinearLayout.LayoutParams(-1,0,1));body=content;content.setPadding(0,0,0,dp(24));
        final String page=settingsPage;final int position=settingsPositions.getInt(page,0);settingsScroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->settingsPositions.putInt(page,y));
        if(page.isEmpty()){
            settingsAccountRow=settingsRow("account","계정",service.account);
            settingsRow("servers","서버 연결","휴대폰 연결 · 스킬 저장소와 피드백");
            settingsBackgroundRow=settingsRow("background","백그라운드와 알림",service.backgroundRunning()?"에이전트 실행 중 · 배터리와 알림 설정":"에이전트 꺼짐 · 배터리와 알림 설정");
            settingsRow("credentials","인증정보","API 토큰 등록 · 교체 · 삭제");
            settingsRow("about","앱 정보와 업데이트","버전 "+appVersion()+" · 업데이트 · 진단");
            settingsSection("대화");
            TextView fontLabel=text("",16);body.addView(fontLabel);
            SeekBar fontSize=new SeekBar(this);body.addView(fontSize);fontSize.setMax(30);
            fontSize.setContentDescription("채팅 글자 크기");fontSize.setProgress((Math.round(chatScale()*100)-50)/5);
            fontLabel.setText("채팅 글자 크기 · "+Math.round(chatScale()*100)+"%");
            fontSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar bar,int progress,boolean user){int value=50+5*progress;fontLabel.setText("채팅 글자 크기 · "+value+"%");if(user)getSharedPreferences("appearance",0).edit().putInt("chatSize",value).apply();}
                public void onStartTrackingTouch(SeekBar bar){}public void onStopTrackingTouch(SeekBar bar){}
            });
            settingsSection("기기");
            button(body,"홈에 대화 위젯 추가",this::pinWidget);
            button(body,"앱 열기",this::showApps);
            if(service.policy!=null&&!workspace.isEmpty())try{JSONObject current=service.store.get(workspace);settingsSection("현재 쓰레드 · "+current.optString("name",""));settingsRow("permissions","승인 방식",policyName(service.policy.mode(workspace))+" · 이 쓰레드에만 적용");}catch(Exception ignored){}
        }else if(page.equals("account"))settingsAccount();
        else if(page.equals("background"))settingsBackground();
        else if(page.equals("servers"))settingsServers();
        else if(page.equals("credentials"))settingsCredentials();
        else if(page.equals("about"))settingsAbout();
        else if(page.equals("permissions"))settingsPermissions();
        // Explanatory copy uses the existing type scale and wraps at the available width.
        for(int i=0;i<content.getChildCount();i++){View child=content.getChildAt(i);if(child instanceof TextView&&!(child instanceof Button)){TextView text=(TextView)child;if(!text.isAccessibilityHeading())text.setTextSize(17);text.setLineHeight(Math.round(27*getResources().getDisplayMetrics().scaledDensity));}}
        settingsScroll.post(()->settingsScroll.scrollTo(0,position));
    }
    private void settingsAccount(){
        accountView=text(service.account,17);body.addView(accountView);
        button(body,"ChatGPT 로그인",()->login(false));button(body,"기기 코드로 로그인",()->login(true));
        button(body,"계정 새로고침",()->service.submit(service::refreshAccount,e->{if(e!=null)toast("계정 확인 실패");render();}));
        button(body,"로그아웃",()->service.submit(service::logout,e->{if(e!=null)toast("진행 중인 대화를 마친 뒤 다시 시도해 주세요");render();}));
    }
    private void settingsBackground(){
        body.addView(text(service.backgroundRunning()?"백그라운드 에이전트 · 실행 중":"백그라운드 에이전트 · 꺼짐",17));
        body.addView(text("화면을 꺼도 작업을 이어갑니다. 서비스 종료 시 에이전트 연결을 닫으며, 이미 완료된 파일 작업은 유지됩니다.",14));
        button(body,service.backgroundRunning()?"백그라운드 서비스 종료":"백그라운드 서비스 시작",()->{
            if(service.backgroundRunning()){service.stopBackground();render();}
            else{startForegroundService(new Intent(this,AgentService.class).setAction(AgentLifetime.START));ui.postDelayed(this::render,300);}
        });
        settingsSection("배터리와 알림");
        android.os.PowerManager power=getSystemService(android.os.PowerManager.class);
        body.addView(text(power.isIgnoringBatteryOptimizations(getPackageName())?"배터리 최적화 · 제한 제외됨":"화면 꺼짐 중 작업을 위해 배터리 제한을 해제해 주세요",14));
        button(body,"배터리 사용 설정",this::openBatterySettings);
        body.addView(text(getSystemService(NotificationManager.class).areNotificationsEnabled()?"작업 알림 · 허용됨":"작업 완료와 승인 요청 알림이 꺼져 있습니다",14));
        button(body,"알림 설정",()->startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName())));
    }
    private void openBatterySettings(){
        android.os.PowerManager power=getSystemService(android.os.PowerManager.class);
        try{Intent intent=new Intent(power.isIgnoringBatteryOptimizations(getPackageName())?android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS:android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            if(!power.isIgnoringBatteryOptimizations(getPackageName()))intent.setData(android.net.Uri.parse("package:"+getPackageName()));startActivity(intent);
        }catch(Exception unavailable){toast("시스템 앱 설정에서 배터리 제한을 해제해 주세요");}
    }
    private void settingsServers(){
        JSONObject cfg=service.sharedPhone.config.read();
        String url=(cfg==null?SharedChatActivity.DEFAULT_ORIGIN:cfg.optString("origin"))+"/shared/";
        settingsSection("웹과 휴대폰");
        body.addView(text(cfg==null?"웹의 설정 → 휴대폰 연결에서 6자리 코드를 발급하세요.":"이 휴대폰에 연결 정보가 저장되어 있습니다.",17));
        TextView address=text(url,17);address.setTextIsSelectable(true);body.addView(address);
        if(cfg==null)button(body,"휴대폰 연결",()->startActivity(new Intent(this,SharedChatActivity.class).putExtra("pairOnly",true)));
        else button(body,"휴대폰 연결 해제",()->SharedChatActivity.disconnect(this,service.sharedPhone.config,cfg,this::render));
        button(body,"웹 주소 복사",()->{
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("웹 주소",url));
            toast("웹 주소를 복사했습니다");
        });
        settingsSection("스킬 저장소와 피드백");
        FeedbackClient feedback=new FeedbackClient(this);
        body.addView(text(feedback.connected()?"서버 · 연결됨":"서버 · 연결 필요",17));
        body.addView(text("대화에서 스킬 공유와 피드백 접수·진행 확인을 요청할 수 있습니다. 내려받은 스킬은 현재 쓰레드에 보관합니다.",14));
        button(body,feedback.connected()?"스킬·피드백 연결 해제":"스킬·피드백 연결",()->{
            if(feedback.connected()){service.submit(feedback::disconnect,e->{toast(e==null?"연결을 해제했습니다":"연결 해제 실패 · 다시 시도해 주세요");render();});return;}
            EditText code=new EditText(this);code.setSingleLine(true);code.setHint("1회용 연결 코드");code.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);code.setTypeface(fileFont());
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("스킬 저장소와 피드백 연결").setView(dialogContent(code)).setNegativeButton("취소",null).setPositiveButton("연결",null).create();dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String value=code.getText().toString();dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);service.submit(()->feedback.pair(value),e->{if(isDestroyed())return;if(e==null){dialog.dismiss();toast("서버를 연결했습니다");render();}else{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);code.setError("연결 실패 · 코드 또는 네트워크를 확인해 주세요");}});});
        });
    }
    private void settingsCredentials(){
        if(service.credentials==null){body.addView(text("인증정보를 준비하지 못했습니다.",17));return;}
        credentialSection(false);
        credentialSection(true);
    }
    private void credentialSection(boolean shared){
        settingsSection(shared?"웹과 폰":"이 기기만");
        if(shared&&(service.sharedPhone==null||service.sharedPhone.config.read()==null)){
            button(body,"휴대폰 연결",()->{settingsPage="servers";render();});return;
        }
        button(body,shared?"공유 인증정보 등록":"기기 인증정보 등록",()->editCredential(null,shared));
        LinearLayout entries=column();body.addView(entries);TextView loading=text("등록된 인증정보 확인 중…",17);entries.addView(loading);
        final JSONArray[] rows={null};final CredentialVault vault=service.credentials;
        service.submit(()->rows[0]=shared?service.sharedCredential("credential_list",new JSONObject()).getJSONArray("credentials"):vault.list(),error->{
            if(isDestroyed())return;entries.removeAllViews();
            if(error!=null){entries.addView(text("인증정보를 읽지 못했습니다. 기존 자료는 보존했습니다.",17));return;}
            if(rows[0].length()==0){entries.addView(text("등록된 인증정보가 없습니다.",17));return;}
            for(int i=0;i<rows[0].length();i++)try{
                JSONObject row=rows[0].getJSONObject(i);String name=row.getString("name");
                entries.addView(text(name+"\n"+row.getString("origin")+"\n"+row.getString("header")+(row.getBoolean("bearer")?" · Bearer":""),17));
                button(entries,name+" · 토큰 교체",()->editCredential(row,shared));
                button(entries,name+" · 삭제",()->new AlertDialog.Builder(this).setTitle("인증정보 삭제").setMessage(name+"을 삭제하면 이를 사용하는 스킬은 다시 등록할 때까지 인증할 수 없습니다. 이미 전송한 요청은 취소되지 않습니다.").setNegativeButton("취소",null).setPositiveButton("삭제",(d,n)->service.submit(()->{if(shared)service.sharedCredential("credential_delete",new JSONObject().put("name",name).put("revision",row.getString("revision")));else vault.remove(name);},e->{if(isDestroyed())return;toast(e==null?"삭제했습니다":"삭제하지 못했습니다");if(screen.equals("settings")&&settingsPage.equals("credentials"))render();})).show());
            }catch(Exception ignored){entries.addView(text("항목을 표시하지 못했습니다.",17));}
        });
    }
    private EditText credentialField(LinearLayout form,String label,String hint,boolean secret){
        TextView title=text(label,17);form.addView(title);EditText field=new EditText(this);field.setId(View.generateViewId());title.setLabelFor(field.getId());field.setContentDescription(label);field.setHint(hint);field.setTextSize(17);field.setTypeface(regular);field.setTextColor(ink);field.setHintTextColor(muted);field.setSingleLine(true);field.setMinHeight(dp(48));
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|(secret?android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD:android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
        field.setSaveEnabled(false);field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(secret?8192:256)});form.addView(field,new LinearLayout.LayoutParams(-1,-2));return field;
    }
    private void editCredential(JSONObject existing,boolean shared){
        final CredentialVault vault=service.credentials;if(vault==null)return;
        LinearLayout form=column();
        EditText name=credentialField(form,"참조 이름","예: notion.personal",false);
        EditText origin=credentialField(form,"허용할 서버 주소","예: https://api.notion.com",false);
        form.addView(text("주소의 서버 이름과 포트가 정확히 일치하는 요청에만 사용합니다. 경로와 쿼리는 입력하지 마세요.",17));
        CheckBox bearer=new CheckBox(this);bearer.setText("Bearer 토큰으로 전송");bearer.setTextSize(17);bearer.setTypeface(regular);bearer.setChecked(true);bearer.setMinHeight(dp(48));form.addView(bearer);
        EditText header=credentialField(form,"인증 헤더","Authorization 또는 X-API-Key",false);header.setText("Authorization");header.setEnabled(false);
        bearer.setOnCheckedChangeListener((b,checked)->{header.setEnabled(!checked&&existing==null);header.setText(checked?"Authorization":"X-API-Key");});
        EditText token=credentialField(form,existing==null?"토큰":"새 토큰","토큰을 붙여넣으세요",true);
        if(existing!=null)try{name.setText(existing.getString("name"));origin.setText(existing.getString("origin"));bearer.setChecked(existing.getBoolean("bearer"));header.setText(existing.getString("header"));name.setEnabled(false);origin.setEnabled(false);bearer.setEnabled(false);header.setEnabled(false);}catch(Exception e){toast("항목을 읽지 못했습니다");return;}
        TextView error=text("",17);error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);form.addView(error);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(form);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle((shared?"웹과 폰 · ":"이 기기만 · ")+(existing==null?"인증정보 등록":"토큰 교체")).setView(dialogContent(scroll)).setNegativeButton("취소",null).setPositiveButton("저장",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.setOnDismissListener(d->token.setText(""));dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String alias=name.getText().toString().trim(),target=origin.getText().toString().trim(),key=header.getText().toString().trim(),value=token.getText().toString();boolean isBearer=bearer.isChecked();
            name.setError(null);origin.setError(null);header.setError(null);token.setError(null);error.setText("");
            try{CredentialVault.validate(alias,target,key,isBearer,value);}catch(Exception invalid){
                String code=invalid.getMessage();EditText field=code.equals("CREDENTIAL_NAME_INVALID")?name:code.equals("CREDENTIAL_HTTPS_ORIGIN_REQUIRED")?origin:code.equals("CREDENTIAL_HEADER_INVALID")?header:token;
                String message=field==name?"영문 소문자로 시작하고 소문자·숫자·점·밑줄·하이픈으로 64자 이내로 입력하세요.":field==origin?"HTTPS 서버 주소만 입력하세요. 경로·쿼리·사용자정보는 제외하세요.":field==header?"Authorization 또는 X-로 시작하는 헤더를 입력하세요.":"공백·줄바꿈 없이 8~8192자의 토큰을 입력하세요.";
                field.setError(message);field.requestFocus();error.setText(message);return;
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);dialog.setCancelable(false);error.setText("저장 중…");
            service.submit(()->{
                if(!shared){vault.save(alias,target,key,isBearer,value,existing!=null);return;}
                JSONObject data=new JSONObject().put("name",alias).put("token",value);
                if(existing==null)data.put("origin",target).put("header",key).put("bearer",isBearer);
                else data.put("revision",existing.getString("revision"));
                service.sharedCredential(existing==null?"credential_create":"credential_replace",data);
            },failure->{
                if(isDestroyed())return;
                if(failure==null){token.setText("");dialog.dismiss();toast("인증정보를 저장했습니다");if(screen.equals("settings")&&settingsPage.equals("credentials"))render();}
                else{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);dialog.setCancelable(true);String message="CREDENTIAL_ALREADY_EXISTS".equals(failure.getMessage())?"같은 이름이 있습니다. 목록에서 토큰 교체를 선택하세요.":"저장을 확인하지 못했습니다. 목록에서 이름과 연결 상태를 확인하세요.";error.setText(message);if("CREDENTIAL_ALREADY_EXISTS".equals(failure.getMessage())){name.setError(message);name.requestFocus();}}
            });
        });
    }
    private void settingsPermissions(){
        if(service.policy!=null){
body.addView(text("이 쓰레드의 대화에 적용됩니다. /permissions로도 변경할 수 있습니다.",17));body.addView(text("FreeHand의 자동 모드는 작업 공간 샌드박스 안에서 실행합니다. 전체 허용은 일반 셸 승인 확인을 생략합니다. 모든 모드에서 셸을 사용할 수 있습니다.",14));
            if(!workspace.isEmpty())try{JSONObject current=service.policy.describe(workspace);body.addView(text("현재 쓰레드 · "+policyName(current.getString("mode")),17));button(body,"이 쓰레드 승인 방식",()->choosePolicy(workspace));button(body,"기억한 허용 범위 확인·철회",this::policyScopes);}catch(Exception ignored){}
            body.addView(text("변경은 다음 턴부터 적용됩니다. 자동 심사·전체 허용에서는 HTTP·Intent의 추가 앱 승인을 생략합니다. Android 권한·백그라운드 화면 열기·피드백 전송 확인은 별도입니다.",14));
        }
    }
    private void settingsAbout(){
        body.addView(text("Android Agent · "+appVersion(),20));
        body.addView(text("업데이트 페이지에서 최신 APK를 내려받을 수 있습니다.",17));
        button(body,"업데이트 페이지 열기",this::openUpdates);
        settingsSection("문제 해결");
        Button toggle=button(body,settingsDiagnostics?"진단 정보 접기":"진단 정보 보기",()->{});
        LinearLayout diagnostics=column();body.addView(diagnostics);diagnostics.addView(text("Android API · "+Build.VERSION.SDK_INT+"\nCodex 런타임 · "+service.runtimeVersion()+"\n셸 점검 · "+service.shellProbe,14));
        button(diagnostics,"진단 정보 복사",()->{String report="{\"appVersion\":\""+appVersion()+"\",\"androidApi\":"+Build.VERSION.SDK_INT+",\"runtime\":\""+service.runtimeVersion()+"\",\"shellProbe\":\""+service.shellProbe+"\"}";((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Android Agent 진단",report));toast("계정·대화 내용을 제외한 진단을 복사했습니다");});
        diagnostics.setVisibility(settingsDiagnostics?View.VISIBLE:View.GONE);
        if(Build.VERSION.SDK_INT>=30)toggle.setStateDescription(settingsDiagnostics?"펼쳐짐":"접힘");toggle.setOnClickListener(v->{settingsDiagnostics=!settingsDiagnostics;diagnostics.setVisibility(settingsDiagnostics?View.VISIBLE:View.GONE);toggle.setText(settingsDiagnostics?"진단 정보 접기":"진단 정보 보기");if(Build.VERSION.SDK_INT>=30)toggle.setStateDescription(settingsDiagnostics?"펼쳐짐":"접힘");});
    }
    private static String policyName(String mode){return mode.equals("full")?"전체 허용":mode.equals("manual")?"직접 확인":"자동 심사";}
    private void choosePolicy(String owner){if(owner.isEmpty())return;final String target=owner;
        String[] labels={"자동 · 작업 공간 샌드박스에서 실행","전체 허용 · 일반 승인 없이 실행","직접 확인 · 필요한 승인을 직접 결정"};
        new AlertDialog.Builder(this).setTitle("쓰레드 승인 방식").setItems(labels,(d,n)->{String mode=new String[]{"auto_review","full","manual"}[n];service.submit(()->service.setPolicy(target,mode),e->{toast(e==null?"저장했습니다. 다음 턴부터 적용됩니다":"승인 방식 저장 실패");render();});}).setNegativeButton("닫기",null).show();
    }
    private void policyScopes(){try{final String owner=workspace;JSONArray scopes=service.policy.describe(owner).getJSONArray("scopes");StringBuilder text=new StringBuilder();for(int i=0;i<scopes.length();i++)text.append(scopes.getString(i)).append("\n\n");new AlertDialog.Builder(this).setTitle("이 쓰레드의 허용 범위").setMessage(text.length()==0?"기억한 범위가 없습니다. 실행 요청에서 범위 기억하기를 선택할 수 있습니다.":text.toString()).setPositiveButton("닫기",null).setNegativeButton("모두 철회",(d,n)->service.submit(()->service.revokePolicy(owner),e->{toast(e==null?"허용 범위를 철회했습니다":"철회 실패");render();})).show();}catch(Exception e){toast("허용 범위를 읽지 못했습니다");}}
    private void showWidgetRequests(){try{
        final String owner=workspace,id=session;JSONArray pending=service.pending(owner,id);
        if(pending.length()==0){toast("대기 중인 실행 요청이 없습니다");return;}
        if(pending.length()==1){showExecution(pending.getJSONObject(0).getString("requestId"));return;}
        String[] labels=new String[pending.length()],tokens=new String[pending.length()];
        for(int i=0;i<pending.length();i++){JSONObject r=pending.getJSONObject(i);labels[i]=(i+1)+". "+WidgetRequests.label(r);tokens[i]=r.getString("requestId");}
        new AlertDialog.Builder(this).setTitle("실행 요청 확인").setItems(labels,(d,n)->{d.dismiss();if(owner.equals(workspace)&&id.equals(session))showExecution(tokens[n]);}).setNegativeButton("닫기",null).show();
    }catch(Exception e){toast("실행 요청을 불러오지 못했습니다");}}
    private void showExecution(String token){final String owner=workspace,id=session;try{
        JSONObject request=service.requests.preview(new DeviceCapabilities.Call(owner,id,"","preview",()->false),token);JSONObject args=request.getJSONObject("arguments");JSONObject preview=new JSONObject(args.toString());preview.remove("headers");
        LinearLayout content=column();String appScope=request.optString("appScope");boolean background=request.optString("status").equals("user_action_required");
        content.addView(text((background?"화면에서 직접 실행해야 하는 요청입니다. 아래 실행을 누르면 이 창을 닫고 요청을 전달합니다.\n\n":"")+request.getString("scope")+"\n\n"+preview.toString(2)+"\n\n앱으로 전달되어도 실제 완료 여부는 별도 확인이 필요합니다.",17));
        RadioGroup choices=new RadioGroup(this);String[] labels=appScope.isEmpty()?new String[]{"이번만 허용","이 쓰레드에서 이 범위 허용"}:new String[]{"이번만 허용","이 쓰레드에서 이 범위 허용","이 쓰레드에서 이 앱 항상 허용"};
        for(int i=0;i<labels.length;i++){RadioButton choice=new RadioButton(this);choice.setId(View.generateViewId());choice.setText(labels[i]);choice.setMinHeight(dp(48));choices.addView(choice);if(i==0)choices.check(choice.getId());}content.addView(choices);
        if(!appScope.isEmpty())content.addView(text("앱 항상 허용: "+args.optString("packageName")+"의 다른 링크와 화면 열기에도 적용됩니다. Android 권한과 백그라운드 제한은 유지됩니다.",14));
        ScrollView scroller=new ScrollView(this);scroller.addView(content);
        new AlertDialog.Builder(this).setTitle("실행 요청 확인").setView(dialogContent(scroller)).setPositiveButton("실행",(d,n)->{int selected=choices.indexOfChild(choices.findViewById(choices.getCheckedRadioButtonId()));d.dismiss();executeRequest(owner,id,token,true,selected==2?"app":selected==1?"scope":"none");}).setNegativeButton("요청 취소",(d,n)->{d.dismiss();executeRequest(owner,id,token,false,"none");}).show();
    }catch(Exception e){toast("요청이 만료되었거나 대화가 바뀌었습니다");}}
    private static String requestLabel(String status){switch(status){case "dispatched":return "앱 열기 요청 전달됨 · 실제 완료 여부는 별도 확인";case "completed":return "외부 요청 응답 수신 · 처리 결과는 별도 확인";case "approval_required":return "실행 승인이 필요합니다";case "user_action_required":return "화면에서 직접 실행이 필요합니다 · 실행 요청 확인";case "cancelled":case "expired":case "policy_changed":return "실행 요청 취소·만료됨";case "policy_denied":return "현재 정책에서 실행할 수 없습니다";case "android_permission_denied":return "Android 권한으로 실행이 거절되었습니다";case "handler_unavailable_or_not_visible":return "처리 가능한 앱을 확인하지 못했습니다";case "attempting":return "실행 요청 전달 중";default:return "실행 결과를 확인하지 못했습니다 · 재실행 전 확인 필요";}}
    private void executeRequest(String owner,String id,String token,boolean allow,String remember){
        final AgentService target=service;if(target==null)return;
        UserActionGate gate=new UserActionGate(android.os.SystemClock.uptimeMillis());
        ui.post(new Runnable(){public void run(){
            boolean active=service==target&&resumed&&!isFinishing()&&!isDestroyed()&&screen.equals("chat")&&owner.equals(workspace)&&id.equals(session);
            UserActionGate.Decision decision=gate.step(android.os.SystemClock.uptimeMillis(),active,!allow||hasWindowFocus());
            if(decision==UserActionGate.Decision.WAIT){ui.postDelayed(this,50);return;}
            if(decision==UserActionGate.Decision.STOP){if(active)toast("실행 화면이 준비되지 않았습니다. 요청을 다시 확인해 주세요.");return;}
            target.visible(AgentActivity.this,owner,id,true);final String[] result={""};
            target.submit(()->result[0]=target.requestAction(owner,id,token,allow,remember).optString("status"),e->{if(e!=null)toast("실행 상태를 확인하지 못했습니다. 요청을 다시 보내지 말고 기록을 확인해 주세요.");else toast(requestLabel(result[0]));refresh();});
        }});
    }
    private void openUpdates(){
        final String url="https://168.107.63.17/android-agent/";
        try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));}
        catch(android.content.ActivityNotFoundException unavailable){
            new AlertDialog.Builder(this).setTitle("브라우저를 열 수 없습니다").setMessage(url)
                .setPositiveButton("링크 복사",(dialog,which)->{((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Android Agent 업데이트",url));toast("업데이트 링크를 복사했습니다");})
                .setNegativeButton("닫기",null).show();
        }
    }
    private void login(boolean device){service.submit(()->service.login(device),e->{if(e!=null){toast("로그인을 시작하지 못했습니다");return;}if(!service.loginCode.isEmpty())new AlertDialog.Builder(this).setTitle("로그인 코드").setMessage(service.loginCode).setPositiveButton("복사",(d,n)->((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("로그인 코드",service.loginCode))).show();try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(service.loginUrl)));}catch(Exception ex){toast("브라우저를 열지 못했습니다");}});}
    private void rememberLocation(){if(widgetComposer())return;if(!workspace.isEmpty()){SharedPreferences prefs=getSharedPreferences("navigation",0);navigationRevision=prefs.getLong("revision",0)+1;prefs.edit().putString("workspace",workspace).putString("session",session).putLong("revision",navigationRevision).apply();}}
    private boolean adoptNavigation(){
        if(widgetComposer())return false;
        SharedPreferences prefs=getSharedPreferences("navigation",0);long revision=prefs.getLong("revision",0);
        if(revision==navigationRevision)return false;
        navigationRevision=revision;ui.removeCallbacks(persistDraft);input=null;
        workspace=prefs.getString("workspace","");session=prefs.getString("session","");if(!workspace.isEmpty())screen="chat";
        restoreLocation();render();if(!session.isEmpty())loadSession();return true;
    }
    private void saveUi(){if(!widgetComposer()&&!resumed&&navigationRevision!=getSharedPreferences("navigation",0).getLong("revision",0))return;rememberLocation();ui.removeCallbacks(persistDraft);if(service==null||input==null||session.isEmpty())return;try{String draft=input.getText().toString();if(service.store.compareAndSaveUi(workspace,session,draftBaseline,draft,widgetComposer()?draftScroll():scroll==null?0:scroll.getScrollY()))draftBaseline=draft;}catch(Exception e){toast("입력 초안을 저장하지 못했습니다");}}
    private boolean draftChanged(){try{JSONArray all=service.store.get(workspace).getJSONArray("sessions");for(int i=0;i<all.length();i++){JSONObject item=all.getJSONObject(i);if(session.equals(item.getString("id")))return !draftBaseline.equals(item.optString("draft"));}}catch(Exception ignored){}return false;}
    private int draftScroll(){try{JSONArray all=service.store.get(workspace).getJSONArray("sessions");for(int i=0;i<all.length();i++)if(session.equals(all.getJSONObject(i).getString("id")))return all.getJSONObject(i).optInt("scrollY");}catch(Exception ignored){}return 0;}
    private void toast(String value){Toast.makeText(this,value,Toast.LENGTH_SHORT).show();}
    @Override protected void onSaveInstanceState(Bundle state){saveUi();state.putString("workspace",workspace);state.putString("session",session);state.putString("screen",screen);state.putString("settingsPage",settingsPage);state.putString("settingsReturn",settingsReturn);state.putBundle("settingsPositions",settingsPositions);state.putBoolean("settingsDiagnostics",settingsDiagnostics);state.putBoolean("floatingRequested",floatingRequested);state.putBoolean("widgetPrepared",widgetPrepared);state.putString("widgetAction",widgetAction);state.putString("widgetPickerSpace",widgetPickerSpace);state.putParcelableArrayList("nativeResults",new java.util.ArrayList<>(nativeResults));fileUi.save(state);super.onSaveInstanceState(state);}
    @Override public void onBackPressed(){
        if(screen.equals("widgetPicker")&&widgetPickerSpace!=null){
            pendingWidgetChoice=null;
            if(showWidgetWorkspaces!=null)showWidgetWorkspaces.run();
            else{widgetPickerSpace=null;render();}
            return;
        }
        if(this instanceof SharedSettingsActivity&&(!screen.equals("settings")||settingsPage.isEmpty()||getIntent().getBooleanExtra("deviceLeaf",false))){finish();return;}if(screen.equals("settings")){settingsBack();return;}if(widgetComposer()){collapseChat();return;}if(floatingChat()&&screen.equals("chat")){collapseChat();return;}if(!screen.equals("home")){saveUi();screen="home";render();}else if(floatingChat())collapseChat();else super.onBackPressed();}
    @Override protected void onResume(){super.onResume();resumed=true;watchShared();if(service!=null){service.visible(this,workspace,session,screen.equals("chat"));if(floatingChat())service.floating.panelVisible(true);if(adoptNavigation())return;if(screen.equals("chat")&&input!=null&&draftChanged()){input=null;render();return;}if(screen.equals("settings")||screen.equals("home"))render();else refresh();}}
    @Override protected void onPause(){resumed=false;watchShared();if(service!=null)service.visible(this,workspace,session,false);saveUi();super.onPause();}
    @Override protected void onStop(){super.onStop();if(floatingChat()&&service!=null)service.floating.panelVisible(false);}
    @Override protected void onDestroy(){sharedFeed.close();if(appsDialog!=null)appsDialog.dismiss();for(MarkdownView view:markdownViews.values())view.release();fileUi.destroy();ui.removeCallbacks(persistDraft);if(service!=null){service.unobserve(refresh);}if(bound)unbindService(binding);super.onDestroy();}
}
