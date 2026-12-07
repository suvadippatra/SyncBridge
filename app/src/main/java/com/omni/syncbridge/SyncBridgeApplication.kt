package com.omni.syncbridge

import android.app.Application
import android.os.Looper
import android.util.Log

/**
 * Custom [Application] installing a global crash shield so background thread/coroutine,
 * socket, OEM reflection, or foreground-service exceptions are surfaced as recoverable
 * in-app alerts via [AppErrorReporter] instead of terminating the process.
 */
class SyncBridgeApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        installGlobalCrashShield()
        ensureBackgroundTransportServiceIfConfigured()
    }

    private fun ensureBackgroundTransportServiceIfConfigured() {
        runCatching {
            val store = com.omni.syncbridge.data.SyncBridgeSettingsStore(this)
            if (store.hasCompletedPermissionOnboarding.value &&
                (store.savedPeers.value.isNotEmpty() || store.backgroundAutoReconnectDefault.value)
            ) {
                HybridTransportService.start(
                    context = this,
                    hubMode = store.resolveIsHubRole(),
                    backpackMode = false
                )
            }
        }
    }

    private fun installGlobalCrashShield() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                AppErrorReporter.reportException(
                    category = AppErrorCategory.SYSTEM,
                    userTitle = "Internal Error Intercepted",
                    throwable = throwable
                )
            } catch (e: Throwable) {
                Log.e("SyncBridgeApp", "Error reporting uncaught exception", e)
            }

            if (!AppErrorReporter.isMainThread(thread)) {
                // Background worker/socket/codec thread: absorb exception safely so app stays alive
                Log.w(
                    "SyncBridgeApp",
                    "Absorbed non-fatal background exception on thread '${thread.name}': ${throwable.message}"
                )
                return@setDefaultUncaughtExceptionHandler
            }

            // On the main UI thread, recover if it's a non-layout service/permission exception
            if (isRecoverableMainThreadException(throwable)) {
                Log.w("SyncBridgeApp", "Recovered main-thread exception: ${throwable.message}")
                restartMainLooperSafely(previousHandler, thread)
                return@setDefaultUncaughtExceptionHandler
            }

            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun isRecoverableMainThreadException(t: Throwable): Boolean {
        val name = t.javaClass.simpleName
        return t is SecurityException ||
            t is IllegalStateException ||
            name == "ForegroundServiceStartNotAllowedException" ||
            name == "RemoteServiceException" ||
            name == "DeadObjectException"
    }

    private fun restartMainLooperSafely(
        fallbackHandler: Thread.UncaughtExceptionHandler?,
        mainThread: Thread
    ) {
        while (true) {
            try {
                Looper.loop()
            } catch (nextThrowable: Throwable) {
                AppErrorReporter.reportException(
                    category = AppErrorCategory.SYSTEM,
                    userTitle = "UI Action Recovered",
                    throwable = nextThrowable
                )
                if (!isRecoverableMainThreadException(nextThrowable)) {
                    fallbackHandler?.uncaughtException(mainThread, nextThrowable)
                    break
                }
            }
        }
    }
}
