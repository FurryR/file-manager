package io.furryr.addon.fixture.consumer

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class ConsumerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "fixture consumer" })
    }
}
