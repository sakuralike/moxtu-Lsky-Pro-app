package sbs.moxtu.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import sbs.moxtu.app.ui.AppViewModel
import sbs.moxtu.app.ui.MoxtuApp

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()
    private val sharedImages = mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sharedImages.value = extractImages(intent)
        setContent { MoxtuApp(model, sharedImages.value) { sharedImages.value = emptyList() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedImages.value = extractImages(intent)
    }

    @Suppress("DEPRECATION")
    private fun extractImages(intent: Intent): List<Uri> {
        if (intent.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE) || intent.type?.startsWith("image/") != true) return emptyList()
        val images = if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        return images.filter { it.scheme == "content" }.distinct().take(200)
    }
}
