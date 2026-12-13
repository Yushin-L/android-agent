package dev.androidagent.probe;

import android.graphics.Insets;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

/** Keep the window full-size and translucent. Only the WebView panel is compact. */
public final class WidgetPanelActivity extends SharedChatActivity {
    @Override protected void showPage(View page){
        getWindow().setLayout(MATCH_PARENT,MATCH_PARENT);
        FrameLayout host=new FrameLayout(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                // Measure again on rotation, split-screen resize and IME changes. On API 29
                // adjustResize has already reduced the available window height.
                float density=getResources().getDisplayMetrics().density;
                int width=MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight();
                int height=MeasureSpec.getSize(heightSpec)-getPaddingTop()-getPaddingBottom();
                LayoutParams panel=(LayoutParams)page.getLayoutParams();
                panel.width=Math.min(Math.round(600*density),Math.max(0,width));
                panel.height=Math.min(Math.round(300*density),Math.max(0,height));
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            host.setOnApplyWindowInsetsListener((view,insets)->{
                int handled=WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime();
                Insets safe=insets.getInsets(handled);
                view.setPadding(safe.left,safe.top,safe.right,safe.bottom);
                // WebView must not subtract the keyboard from this already resized panel.
                return new WindowInsets.Builder(insets).setInsets(handled,Insets.NONE).build();
            });
        }
        host.addView(page,new FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        host.setOnClickListener(v->getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(),0));
        setContentView(host);
        host.requestApplyInsets();
    }
}
