package com.laplacelist.android

import android.app.Application
import android.os.Build
import androidx.work.WorkManager
import com.laplacelist.android.background.LaPlaceDaemonService
import com.laplacelist.android.background.NotificationHelper
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.LocalStateStore

class LaPlaceApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)

        val procName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            packageName
        }

        // Only initialize UI Repository & clean up legacy WorkManager in the main UI process;
        // `:daemon` process runs LaPlaceDaemonService exclusively with zero duplicate WebSockets!
        if (!procName.endsWith(":daemon")) {
            runCatching { WorkManager.getInstance(this).cancelAllWork() }
            val store = LocalStateStore(this)
            if (store.activeProfile() != null) {
                LaPlaceDaemonService.start(this)
            }
            AppRepository.get(this)
        }
    }
}
