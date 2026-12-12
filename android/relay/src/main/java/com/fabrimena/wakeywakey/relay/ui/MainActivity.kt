package com.fabrimena.wakeywakey.relay.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.fabrimena.wakeywakey.relay.relay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { RelayTheme { RelayScreen() } }
    }

    override fun onStart() {
        super.onStart()
        relay.screenVisible.value = true
    }

    override fun onStop() {
        relay.screenVisible.value = false
        super.onStop()
    }
}
