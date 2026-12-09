package dev.androidagent.probe;

import android.app.*;
import android.appwidget.*;
import android.content.*;
import android.os.Bundle;
import android.net.Uri;
import android.widget.RemoteViews;
import org.json.*;

public final class ChatWidget extends AppWidgetProvider {
    static final String LATEST="agent.widget.LATEST";
    static int resource(Context c,String type,String name){return c.getResources().getIdentifier(name,type,c.getPackageName());}
    static int id(Context c,String name){return resource(c,"id",name);}
    static int[] ids(Context c){return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c,ChatWidget.class));}
    static boolean valid(Context c,int id){for(int value:ids(c))if(value==id)return true;return false;}
    static Intent entry(Context c,int id,String action){return new Intent(c,WidgetComposeActivity.class).setData(Uri.parse("android-agent://widget/"+id+"/"+action)).putExtra("widgetId",id).putExtra("widgetAction",action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);}
    private static PendingIntent click(Context c,int id,String action){return PendingIntent.getActivity(c,0,entry(c,id,action),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    static void update(Context c,int widget,boolean latest){
        try{
            JSONObject snapshot=WidgetState.read(c,widget);RemoteViews view=new RemoteViews(c.getPackageName(),resource(c,"layout","chat_widget"));
            String name=snapshot.optString("name","쓰레드 선택");view.setTextViewText(id(c,"widget_title"),name+" ▾");
            long time=snapshot.optLong("time");String when=time==0?"":android.text.format.DateFormat.format("MM/dd HH:mm",time).toString();
            view.setTextViewText(id(c,"widget_status"),snapshot.optString("status","쓰레드를 선택해 주세요")+(when.isEmpty()?"":" · "+when+" 기준"));
            view.setTextViewText(id(c,"widget_empty"),snapshot.optString("empty","아직 표시할 대화가 없습니다. 메시지를 작성해 보세요."));
            Intent adapter=new Intent(c,WidgetRowsService.class).putExtra("widgetId",widget).setData(Uri.parse("android-agent://widget/"+widget+"/rows"));
            if(android.os.Build.VERSION.SDK_INT>=31){
                RemoteViews.RemoteCollectionItems.Builder collection=new RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(false).setViewTypeCount(4);
                JSONArray rows=snapshot.optJSONArray("rows");if(rows!=null)for(int n=0;n<rows.length();n++)collection.addItem(n,WidgetRowsService.row(c,rows.getJSONObject(n),widget));
                view.setRemoteAdapter(id(c,"widget_messages"),collection.build());
            }else{
                adapter.setData(Uri.parse("android-agent://widget/"+widget+"/rows/"+Uri.encode(snapshot.optString("workspace"))+"/"+Uri.encode(snapshot.optString("session"))));
                view.setRemoteAdapter(id(c,"widget_messages"),adapter);
            }view.setEmptyView(id(c,"widget_messages"),id(c,"widget_empty"));
            // Collection fill-in requires a mutable template. The explicit, non-exported Activity
            // validates widget/workspace/session/message/block against the display cache and source.
            Intent detail=new Intent(c,WidgetDetailActivity.class).setData(Uri.parse("android-agent://widget/"+widget+"/detail/"+Uri.encode(snapshot.optString("session")))).putExtra("widgetId",widget).putExtra("workspace",snapshot.optString("workspace")).putExtra("session",snapshot.optString("session"));
            view.setPendingIntentTemplate(id(c,"widget_messages"),PendingIntent.getActivity(c,0,detail,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_MUTABLE));
            view.setOnClickPendingIntent(id(c,"widget_title"),click(c,widget,"select"));view.setOnClickPendingIntent(id(c,"widget_new"),click(c,widget,"new"));
            view.setOnClickPendingIntent(id(c,"widget_status"),click(c,widget,"compose"));
            String requests=WidgetRequests.summary(snapshot.optJSONArray("requests"));
            view.setViewVisibility(id(c,"widget_requests"),requests.isEmpty()?android.view.View.GONE:android.view.View.VISIBLE);
            view.setTextViewText(id(c,"widget_requests"),requests);
            Intent review=entry(c,widget,"requests").putExtra("workspace",snapshot.optString("workspace")).putExtra("session",snapshot.optString("session"));
            view.setOnClickPendingIntent(id(c,"widget_requests"),PendingIntent.getActivity(c,0,review,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));
            view.setOnClickPendingIntent(id(c,"widget_compose"),click(c,widget,"compose"));
            view.setOnClickPendingIntent(id(c,"widget_attach"),click(c,widget,"attach"));
            Intent end=new Intent(c,ChatWidget.class).setAction(LATEST).setData(Uri.parse("android-agent://widget/"+widget+"/latest")).putExtra("widgetId",widget);
            view.setOnClickPendingIntent(id(c,"widget_latest"),PendingIntent.getBroadcast(c,widget,end,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));
            if(latest){JSONArray rows=snapshot.optJSONArray("rows");view.setScrollPosition(id(c,"widget_messages"),Math.max(0,rows==null?0:rows.length()-1));}
            AppWidgetManager manager=AppWidgetManager.getInstance(c);android.os.Parcel parcel=android.os.Parcel.obtain();try{view.writeToParcel(parcel,0);if(android.os.Build.VERSION.SDK_INT>=31&&parcel.dataSize()>650000){view.setRemoteAdapter(id(c,"widget_messages"),new RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(4).build());view.setTextViewText(id(c,"widget_empty"),"대화 표시가 큽니다. 입력창에서 원문을 확인하세요.");}}finally{parcel.recycle();}
            manager.updateAppWidget(widget,view);if(android.os.Build.VERSION.SDK_INT<31)manager.notifyAppWidgetViewDataChanged(widget,id(c,"widget_messages"));
        }catch(Exception ignored){}
    }
    @Override public void onUpdate(Context c,AppWidgetManager m,int[] ids){for(int id:ids)update(c,id,true);}
    @Override public void onAppWidgetOptionsChanged(Context c,AppWidgetManager m,int id,Bundle options){update(c,id,false);}
    @Override public void onDeleted(Context c,int[] ids){for(int id:ids)WidgetState.remove(c,id);}
    @Override public void onRestored(Context c,int[] oldIds,int[] newIds){for(int i=0;i<oldIds.length;i++){WidgetState.select(c,newIds[i],WidgetState.selected(c,oldIds[i]));WidgetState.remove(c,oldIds[i]);}onUpdate(c,AppWidgetManager.getInstance(c),newIds);}
    @Override public void onReceive(Context c,Intent intent){if(LATEST.equals(intent.getAction())){int id=intent.getIntExtra("widgetId",-1);if(valid(c,id))update(c,id,true);}else super.onReceive(c,intent);}
}
