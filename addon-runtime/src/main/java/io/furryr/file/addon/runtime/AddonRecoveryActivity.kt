package io.furryr.file.addon.runtime

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Where an external caller lands when the addon component it named is gone:
 * a disabled addon, a dropped generation, or a task persisted from a version
 * that is no longer installed. The host never silently loads a different build.
 */
class AddonRecoveryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val addonId = intent?.getStringExtra(PLUGIN_EXTRA_ID)
        val target = intent?.getStringExtra(PLUGIN_EXTRA_CLASS)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(TextView(context).apply {
                text = context.getString(android.R.string.dialog_alert_title)
                textSize = 20f
            })
            addView(TextView(context).apply {
                text = buildString {
                    append(addonId ?: "unknown addon")
                    if (target != null) append(" · ").append(target)
                }
                textSize = 14f
            })
            addView(TextView(context).apply {
                text = "This addon is not available in the current generation."
                textSize = 14f
            })
        })
    }
}

/**
 * The one exported entry point. An outside app can only name the host package;
 * the jump activity maps `(addonId, component)` onto the same stub envelope the
 * internal path uses, so external callers never need a addon declaration.
 */
class AddonEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val addonId = intent?.getStringExtra(PLUGIN_EXTRA_ID)
        val component = intent?.getStringExtra(PLUGIN_EXTRA_CLASS)
        if (addonId == null || component == null) {
            finish()
            return
        }
        val forward = Intent(this, AddonStandardActivityStub::class.java)
            .putExtra(PLUGIN_EXTRA_ID, addonId)
            .putExtra(PLUGIN_EXTRA_CLASS, component)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(forward)
        finish()
    }
}
