package uk.daviduk.photosort

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uk.daviduk.photosort.ui.LockScreen
import uk.daviduk.photosort.ui.PhotoSortScreens
import uk.daviduk.photosort.ui.PhotoSortTheme
import uk.daviduk.photosort.ui.Thumbs

/** Locks whenever it leaves the screen. Screenshots and the recent apps preview are blocked. */
class MainActivity : ComponentActivity() {
    private var unlocked by mutableStateOf(false)
    private var lockMessage by mutableStateOf<String?>(null)
    /** Goes up each time the app comes back, so permissions are checked again. */
    private var resumes by mutableIntStateOf(0)
    private var asking: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setRecentsScreenshotEnabled(false)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PhotoSortTheme {
                if (unlocked) PhotoSortScreens(application as PhotoSortApp, resumes)
                else LockScreen(lockMessage, ::unlock)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumes++
        if (!unlocked && asking == null) unlock()
    }

    override fun onStop() {
        super.onStop()
        unlocked = false
        Thumbs.clear()
    }

    private fun unlock() {
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            lockMessage = "Set a screen lock (PIN, password or fingerprint) in Android settings first. PhotoSort uses it to keep your photos private."
            return
        }
        lockMessage = null
        asking?.cancel()
        val signal = CancellationSignal()
        asking = signal
        BiometricPrompt.Builder(this)
            .setTitle("Unlock PhotoSort")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
            .authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (asking === signal) asking = null
                    unlocked = true
                }

                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    if (asking === signal) asking = null
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) {
                        lockMessage = message.toString()
                    }
                }
            })
    }
}
