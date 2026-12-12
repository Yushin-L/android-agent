package dev.androidagent.probe;

/** Translucent input-only entry. Uses the same draft, attachments and send path as the app. */
public final class WidgetComposeActivity extends AgentActivity {
    @Override public void onCreate(android.os.Bundle state){
        super.onCreate(state);
        if(android.os.Build.VERSION.SDK_INT>=33){
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::onBackPressed);
        }
    }
    @Override protected boolean widgetComposer(){return true;}
}
