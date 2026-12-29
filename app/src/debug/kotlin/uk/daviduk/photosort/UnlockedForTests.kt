package uk.daviduk.photosort

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import uk.daviduk.photosort.ui.PhotoSortScreens
import uk.daviduk.photosort.ui.PhotoSortTheme

/** Emulator tests only. See src/debug/AndroidManifest.xml. */
class UnlockedForTests : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PhotoSortTheme { PhotoSortScreens(application as PhotoSortApp, 0) } }
    }
}
