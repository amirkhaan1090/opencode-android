package ir.opencodeapp

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.opencodeapp.ui.LocalStr
import ir.opencodeapp.ui.Root
import ir.opencodeapp.ui.Str
import ir.opencodeapp.ui.theme.StudioTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        val app = application as App
        app.onLink(intent?.dataString)
        setContent {
            val lang by app.prefs.lang.collectAsStateWithLifecycle()
            val theme by app.prefs.theme.collectAsStateWithLifecycle()
            val dynamic by app.prefs.dynamic.collectAsStateWithLifecycle()
            val dark = when (theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            val fa = lang == "fa"
            StudioTheme(dark = dark, dynamic = dynamic) {
                CompositionLocalProvider(LocalStr provides Str(fa), LocalLayoutDirection provides if (fa) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Root(app)
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); (application as App).onLink(intent.dataString) }

    override fun onResume() { super.onResume(); (application as App).hub.foreground = true }
    override fun onPause() { super.onPause(); (application as App).hub.foreground = false }
}
