package com.ai.phoneagent.automation;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Lives in the test APK's own process. Only use framework classes here because the target
 * application's libraries (including Kotlin) are not on this process's classpath.
 */
public final class ChannelFixtureActivity extends Activity {
    private int clicks;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText("Fixture button");
        button.setOnClickListener(view -> button.setText("Received " + ++clicks));
        column.addView(button);
        for (int i = 0; i < 5; i++) {
            TextView row = new TextView(this);
            row.setText("Fixture row " + i);
            column.addView(row);
        }
        setContentView(column);
    }
}
