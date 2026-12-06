package io.furryr.addon.fixture.producer

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class ProducerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "fixture producer" })
    }
}
