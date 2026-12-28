package com.ai.phoneagent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.IntentCompat

/** Foreground launcher only. Isolated displays are owned by ActionExecutor. */
class LaunchProxyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            // Never replay an interrupted launch, or redirect an obsolete
            // isolated-display intent onto the user's foreground screen.
            if (savedInstanceState != null || intent.hasExtra("display_id")) return
            val target = IntentCompat.getParcelableExtra(intent, EXTRA_TARGET, Intent::class.java) ?: return
            if (target.component == null) return
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (_: RuntimeException) {
            // The target can disappear between resolution and launch. The
            // engine verifies the foreground package on the next observation.
        } finally {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val EXTRA_TARGET = "target_intent"

        fun launch(context: Context, target: Intent) {
            context.startActivity(Intent(context, LaunchProxyActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(EXTRA_TARGET, target))
        }
    }
}
