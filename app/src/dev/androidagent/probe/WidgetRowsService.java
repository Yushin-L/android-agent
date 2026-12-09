package dev.androidagent.probe;
import android.content.Intent;
import android.widget.*;
import org.json.*;

public final class WidgetRowsService extends RemoteViewsService {
    static RemoteViews row(android.content.Context context,JSONObject item){return row(context,item,0);}
    static RemoteViews row(android.content.Context context,JSONObject item,int widget){
        String role=item.optString("role"),text=item.optString("text");boolean user=role.equals("나")||role.startsWith("나 ·");
        String kind=item.optString("kind");boolean block=kind.equals("code")||kind.equals("table");
        RemoteViews view=new RemoteViews(context.getPackageName(),ChatWidget.resource(context,"layout",user?"widget_user_message":kind.equals("table")?"widget_table":block?"widget_block":"widget_message"));
        CharSequence display=text;
        if(!user&&role.startsWith("Android Agent"))try{
            JSONObject rendered=item.optBoolean("markdownRendered")?item:WidgetMarkdown.render(text);
            display=styled(rendered);
        }catch(Exception ignored){}
        view.setTextViewText(ChatWidget.id(context,"widget_text"),display);
        view.setContentDescription(ChatWidget.id(context,"widget_text"),(user?"내 메시지 · ":role+" · ")+display);
        if(block)try{
            String label=kind.equals("code")?item.optString("language"):"표";if(label.isEmpty())label="코드";
            view.setTextViewText(ChatWidget.id(context,"widget_block_label"),label+(item.optBoolean("continued")?" · 계속":""));
            if(kind.equals("table"))view.setViewVisibility(ChatWidget.id(context,"widget_block_label"),item.optBoolean("continued")?android.view.View.VISIBLE:android.view.View.GONE);
            view.setViewVisibility(ChatWidget.id(context,"widget_text"),android.view.View.VISIBLE);view.removeAllViews(ChatWidget.id(context,"widget_cells"));
            view.setTextViewTextSize(ChatWidget.id(context,"widget_text"),android.util.TypedValue.COMPLEX_UNIT_SP,kind.equals("code")?15:17);
            if(kind.equals("code")){android.text.SpannableString code=new android.text.SpannableString(text);code.setSpan(new android.text.style.TypefaceSpan("monospace"),0,code.length(),0);view.setTextViewText(ChatWidget.id(context,"widget_text"),code);view.setTextViewTextSize(ChatWidget.id(context,"widget_text"),android.util.TypedValue.COMPLEX_UNIT_SP,15);}
            JSONArray table=item.optJSONArray("tableRows");
            if(table!=null&&table.length()>0)renderTable(context,view,item,table,widget);
            view.setOnClickFillInIntent(ChatWidget.id(context,"widget_detail"),new Intent().putExtra("message",item.optString("message")).putExtra("block",item.optInt("block",-1)));
        }catch(Exception ignored){}
        return view;
    }
    private static void renderTable(android.content.Context context,RemoteViews view,JSONObject item,JSONArray table,int widget)throws Exception{
        int width=android.appwidget.AppWidgetManager.getInstance(context).getAppWidgetOptions(widget).getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,200);
        float scale=context.getResources().getConfiguration().fontScale;
        JSONArray headers=table.getJSONArray(0);
        int[][] bands=WidgetTable.columnGroups(headers.length(),width,scale);
        if(bands.length==0)return;
        view.setViewVisibility(ChatWidget.id(context,"widget_text"),android.view.View.GONE);
        if(bands.length>1){
            view.setViewVisibility(ChatWidget.id(context,"widget_block_label"),android.view.View.VISIBLE);
            view.setTextViewText(ChatWidget.id(context,"widget_block_label"),(item.optBoolean("continued")?"표 · 계속 · ":"")+"열을 나누어 표시 · 첫 열 반복");
        }
        for(int[] band:bands){
            RemoteViews grid=new RemoteViews(context.getPackageName(),ChatWidget.resource(context,"layout","widget_table_grid"));
            for(int ri=0;ri<table.length();ri++){
                JSONArray cells=table.getJSONArray(ri);
                RemoteViews row=new RemoteViews(context.getPackageName(),ChatWidget.resource(context,"layout","widget_table_row"));
                row.setInt(ChatWidget.id(context,"widget_table_row"),"setBackgroundColor",context.getColor(ChatWidget.resource(context,"color",ri==0?"widget_table_header":"widget_surface")));
                for(int ci:band){
                    JSONObject cell=cells.optJSONObject(ci);
                    if(cell==null)cell=new JSONObject().put("text","");
                    RemoteViews child=new RemoteViews(context.getPackageName(),ChatWidget.resource(context,"layout","widget_cell"));
                    CharSequence value=styled(cell);
                    if(ri==0){android.text.SpannableString bold=new android.text.SpannableString(value);bold.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),0,bold.length(),0);value=bold;}
                    int id=ChatWidget.id(context,"widget_cell");child.setTextViewText(id,value);
                    String header=headers.getJSONObject(ci).optString("text");
                    child.setContentDescription(id,(ri==0?"열 제목 · ":(item.optInt("rowStart",1)+ri-1)+"행 · "+header+" · ")+(value.length()==0?"빈 셀":value));
                    String align=cell.optString("align");child.setInt(id,"setGravity",android.view.Gravity.TOP|(align.equals("RIGHT")?android.view.Gravity.RIGHT:align.equals("CENTER")?android.view.Gravity.CENTER_HORIZONTAL:android.view.Gravity.LEFT));
                    row.addView(ChatWidget.id(context,"widget_table_row"),child);
                }
                grid.addView(ChatWidget.id(context,"widget_table_grid"),row);
            }
            view.addView(ChatWidget.id(context,"widget_cells"),grid);
        }
    }
    static CharSequence styled(JSONObject rendered)throws Exception{
        android.text.SpannableStringBuilder styled=new android.text.SpannableStringBuilder(rendered.optString("text"));JSONArray spans=rendered.optJSONArray("spans");
        if(spans!=null)for(int i=0;i<spans.length();i++){JSONObject span=spans.getJSONObject(i);int left=Math.max(0,span.optInt("start")),right=Math.min(styled.length(),span.optInt("end"));if(left>=right)continue;Object style=null;String kind=span.optString("kind");
            if(kind.equals("bold"))style=new android.text.style.StyleSpan(android.graphics.Typeface.BOLD);
            else if(kind.equals("italic"))style=new android.text.style.StyleSpan(android.graphics.Typeface.ITALIC);
            else if(kind.equals("strike"))style=new android.text.style.StrikethroughSpan();
            else if(kind.equals("heading"))style=new android.text.style.RelativeSizeSpan(Math.max(18,28-span.optInt("value")*2)/17f);
            else if(kind.equals("code"))style=new android.text.style.TypefaceSpan("monospace");
            if(style!=null)styled.setSpan(style,left,right,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }return styled;
    }
    @Override public RemoteViewsFactory onGetViewFactory(Intent intent){
        final int widget=intent.getIntExtra("widgetId",-1);
        return new RemoteViewsFactory(){
            private JSONArray rows=new JSONArray();
            public void onCreate(){onDataSetChanged();}
            public void onDataSetChanged(){JSONArray value=WidgetState.read(WidgetRowsService.this,widget).optJSONArray("rows");rows=value==null?new JSONArray():value;}
            public void onDestroy(){rows=new JSONArray();}
            public int getCount(){return rows.length();}
            public RemoteViews getViewAt(int position){JSONObject item=rows.optJSONObject(position);return item==null?null:row(WidgetRowsService.this,item,widget);}
            public RemoteViews getLoadingView(){return null;}
            public int getViewTypeCount(){return 4;}
            public long getItemId(int position){return position;}
            public boolean hasStableIds(){return false;}
        };
    }
}
