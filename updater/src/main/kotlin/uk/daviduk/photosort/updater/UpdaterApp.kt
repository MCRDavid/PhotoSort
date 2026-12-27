package uk.daviduk.photosort.updater

import android.app.Application
import org.lsposed.hiddenapibypass.HiddenApiBypass

class UpdaterApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // ShizukuInstaller uses Android's hidden installer constructors.
        HiddenApiBypass.addHiddenApiExemptions("Landroid/content/pm/")
        Updates.init(this)
    }
}
