package com.project.lol

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension
import java.io.BufferedReader
import java.io.FileReader
import java.net.InetAddress

class SpotiPlayApp : Application() {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val TAG = "SpotiPlayApp"

        @Volatile
        private var geckoRuntime: GeckoRuntime? = null

        @Volatile
        var mainSession: org.mozilla.geckoview.GeckoSession? = null

        @Volatile
        var builtInExtension: WebExtension? = null

        @Volatile
        var activePort: WebExtension.Port? = null

        @Volatile
        var messageListener: ((Any) -> Unit)? = null

        @Volatile
        var portConnectedListener: ((WebExtension.Port) -> Unit)? = null

        @Volatile
        var extensionReadyListener: ((WebExtension) -> Unit)? = null

        val sharedMessageDelegate = object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                Log.d(TAG, "WebExtension native port connected")
                activePort = port
                portConnectedListener?.invoke(port)
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        messageListener?.invoke(message)
                    }
                    override fun onDisconnect(port: WebExtension.Port) {
                        if (activePort == port) activePort = null
                    }
                })
            }

            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender
            ): GeckoResult<Any>? {
                messageListener?.invoke(message)
                return null
            }
        }

        /**
         * Robust main-process check using /proc/self/cmdline.
         * ActivityManager.runningAppProcesses() can return null in Gecko sub-processes,
         * causing duplicate GeckoRuntime creation. This method works in ALL processes.
         *
         * Returns true ONLY for the main app process (process name == package name).
         * Gecko child processes have a ":" suffix (e.g. com.project.lol:tab_disable_art_image_29).
         */
        fun isMainProcess(context: Context): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    getProcessName() == context.packageName
                } else {
                    // Read /proc/self/cmdline directly — works in all subprocesses
                    val cmdline = BufferedReader(FileReader("/proc/self/cmdline")).use { it.readLine() }
                    cmdline?.split("\u0000")?.firstOrNull()?.trim() == context.packageName
                }
            } catch (e: Exception) {
                // Fallback: ActivityManager (less reliable in subprocesses)
                val pid = Process.myPid()
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName == context.packageName
            }
        }

        @Synchronized
        fun getOrCreateRuntime(context: Context): GeckoRuntime? {
            val appContext = context.applicationContext
            // ⚠️ CRITICAL: Never create GeckoRuntime in Gecko sub-processes.
            // All sub-processes (crashhelper, gpu, tab) share the package name but
            // have ":" in their process name. Only the main process should own the runtime.
            if (!isMainProcess(appContext)) {
                Log.d(TAG, "Skipping GeckoRuntime creation in subprocess")
                return null
            }
            geckoRuntime?.let { return it }

            return if (Looper.myLooper() == Looper.getMainLooper()) {
                createGeckoRuntime(appContext)
            } else {
                var runtime: GeckoRuntime? = null
                val latch = java.util.concurrent.CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    runtime = createGeckoRuntime(appContext)
                    latch.countDown()
                }
                latch.await()
                runtime
            }
        }

        private fun createGeckoRuntime(context: Context): GeckoRuntime? {
            geckoRuntime?.let { return it }

            val settings = GeckoRuntimeSettings.Builder()
                .aboutConfigEnabled(false)
                .consoleOutput(BuildConfig.DEBUG)
                .remoteDebuggingEnabled(BuildConfig.DEBUG)
                .javaScriptEnabled(true)
                .forceUserScalableEnabled(false)
                .loginAutofillEnabled(false)
                .build()

            val runtime = GeckoRuntime.create(context, settings)

            // Handle GeckoRuntime shutdown gracefully.
            // This fires when GeckoView's crash-reporter detects an issue (e.g. SELinux
            // denying a netlink socket on Nothing Phone / other hardened ROMs).
            // We recreate the runtime on the next getOrCreateRuntime() call rather than
            // crashing the whole app.
            runtime.delegate = GeckoRuntime.Delegate {
                Log.w(TAG, "GeckoRuntime shutdown requested — will recreate on next access")
                // Null out the reference so the next call recreates it
                geckoRuntime = null
                builtInExtension = null
                activePort = null
            }

            // Ensure the built-in WebExtension is installed and bound before sessions load
            runtime.webExtensionController
                .ensureBuiltIn("resource://android/assets/extension/", "spotiplay@project.lol")
                .accept(
                    { ext ->
                        Handler(Looper.getMainLooper()).post {
                            if (ext != null && runtime === geckoRuntime) {
                                ext.setMessageDelegate(sharedMessageDelegate, "com.project.lol")
                                builtInExtension = ext
                                extensionReadyListener?.invoke(ext)
                                extensionReadyListener = null
                            }
                        }
                    },
                    { e -> Log.e(TAG, "Built-in WebExtension ensureBuiltIn failed", e) }
                )

            geckoRuntime = runtime
            Log.d(TAG, "GeckoRuntime pre-warmed successfully")
            return runtime
        }
    }

    override fun onCreate() {
        super.onCreate()

        // Guard: only run in main process
        if (!isMainProcess(this)) {
            Log.d(TAG, "onCreate() skipped — not main process")
            return
        }

        // Pre-warm GeckoRuntime synchronously on main thread (required by GeckoView API).
        // The runtime creation is fast enough (~50ms) that it doesn't block the splash.
        // The heavy lifting (JS engine, Widevine) happens lazily in GeckoView.
        getOrCreateRuntime(this)

        // DNS pre-fetch on background thread to warm TCP connections before page load
        applicationScope.launch {
            listOf("open.spotify.com", "api.spotify.com", "spclient.wg.spotify.com").forEach { host ->
                runCatching { InetAddress.getByName(host) }
            }
        }
    }
}
