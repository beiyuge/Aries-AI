package com.ai.phoneagent.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** Navigation and themed Compose hosts can wrap the same activity several times. */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
