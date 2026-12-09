package dev.androidagent.probe;

/** Translucent input-only entry. Uses the same draft, attachments and send path as the app. */
public final class WidgetComposeActivity extends AgentActivity {
    @Override protected boolean widgetComposer(){return true;}
}
