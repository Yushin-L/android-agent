package dev.androidagent.probe;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Public launcher. Only the private shared screen accepts notification and device actions. */
public final class SharedHomeActivity extends Activity {
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        startActivity(new Intent(this,SharedChatActivity.class).setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
}
