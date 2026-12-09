package io.github.icexxl.etax.channel.vscreen

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import roro.stellar.Stellar
import roro.stellar.userservice.ServiceMode
import roro.stellar.userservice.StellarUserService
import roro.stellar.userservice.UserServiceArgs
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Blocking privileged display API. Call from a worker thread. */
object VScreenBackend {
    enum class State { NOT_INSTALLED, NOT_RUNNING, NEED_PERMISSION, READY }
    data class Created(val displayId: Int, val flags: Int)
    data class Existing(
        val displayId: Int,
        val name: String?,
        val width: Int,
        val height: Int,
        val dpi: Int,
        val flags: Int,
    )
    data class DisplayTask(val taskId: Int, val component: String?, val visible: Boolean, val activityType: Int, val rootTop: String?) {
        val pkg: String? get() = (rootTop ?: component)?.substringBefore('/')
    }
    data class DisplayRotation(val rotation: Int, val logicalWidth: Int, val logicalHeight: Int)
    data class MainArrivalRecord(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val fromDisplayId: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val currentDisplayId: Int,
        val topActivity: String?,
    )
    data class MainArrivalsResult(
        val arrivals: List<MainArrivalRecord>,
        val listening: Boolean,
    )
    data class FinishResult(
        val keptPackages: List<String>,
        val closedEntries: List<String>,
        val note: String?,
    )

    private val mutableReadiness = MutableStateFlow(State.NOT_INSTALLED)
    val readiness: StateFlow<State> = mutableReadiness.asStateFlow()
    @Volatile private var app: Application? = null
    @Volatile private var binder: IBinder? = null
    @Volatile private var latch: CountDownLatch? = null
    private val lock = Any()
    @Volatile private var lastStartError: String? = null
    private val received = Stellar.OnBinderReceivedListener { refresh() }
    private val dead = Stellar.OnBinderDeadListener { binder = null; refresh() }
    private val permission = Stellar.OnRequestPermissionResultListener { _, _, _ -> refresh() }
    private val connection = object : StellarUserService.ServiceCallback {
        override fun onServiceConnected(service: IBinder) {
            lastStartError = null
            binder = service.takeIf { it.pingBinder() }
            latch?.countDown()
        }

        override fun onServiceDisconnected() { binder = null }

        override fun onServiceStartFailed(errorCode: Int, message: String) {
            lastStartError = "code=$errorCode $message"
            latch?.countDown()
        }
    }
    private val args by lazy {
        val appVersionCode = app?.let { application ->
            runCatching {
                application.packageManager.getPackageInfo(application.packageName, 0).longVersionCode
            }.getOrDefault(1L)
        } ?: 1L
        UserServiceArgs.Builder(VScreenDisplayService::class.java)
            .processNameSuffix("vscreen")
            .debug(false)
            .versionCode(appVersionCode * 100L + VScreenDisplayService.PROTOCOL)
            .serviceMode(ServiceMode.DAEMON)
            .build()
    }

    @Synchronized fun init(application: Application) {
        if (app != null) return
        app = application
        Stellar.addBinderReceivedListenerSticky(received)
        Stellar.addBinderDeadListener(dead)
        Stellar.addRequestPermissionResultListener(permission)
        refresh()
    }
    fun refresh() {
        val alive = runCatching { Stellar.pingBinder() }.getOrDefault(false)
        mutableReadiness.value = when {
            alive && runCatching { Stellar.checkSelfPermission() }.getOrDefault(false) -> State.READY
            alive -> State.NEED_PERMISSION
            installedManager() != null -> State.NOT_RUNNING
            else -> State.NOT_INSTALLED
        }
        if (mutableReadiness.value != State.READY) binder = null
    }
    private fun installedManager(): String? = listOf("roro.stellar.manager", "moe.shizuku.privileged.api").firstOrNull {
        runCatching { app?.packageManager?.getPackageInfo(it, 0) != null }.getOrDefault(false)
    }
    fun isReady(): Boolean = readiness.value == State.READY
    fun requestPermission(): Boolean = runCatching {
        if (!Stellar.pingBinder() || Stellar.shouldShowRequestPermissionRationale()) false
        else { Stellar.requestPermission(requestCode = 0xC1A4D); true }
    }.getOrDefault(false)
    fun openManager(context: Context) {
        val intent = installedManager()?.let { context.packageManager.getLaunchIntentForPackage(it) }
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/roro2239/Stellar"))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    private fun service(): IBinder {
        binder?.takeIf { it.isBinderAlive }?.let { return it }
        check(isReady()) { "Stellar not ready" }
        synchronized(lock) {
            binder?.takeIf { it.isBinderAlive }?.let { return it }
            val waiting = CountDownLatch(1); latch = waiting
            StellarUserService.bindUserService(args, connection)
            check(waiting.await(10, TimeUnit.SECONDS)) { "Stellar service connection timed out" }
            return binder ?: error("Stellar service connection failed: ${lastStartError ?: "unknown"}")
        }
    }
    private fun <T> call(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): Result<T> = runCatching {
        check(isReady()) { "Stellar permission is unavailable" }
        val b = service(); val data = Parcel.obtain(); val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR); write(data)
            check(b.transact(code, data, reply, 0)) { "Unsupported service transaction $code" }
            check(reply.readInt() == 0) { reply.readString() ?: "Service error" }
            read(reply)
        } finally { data.recycle(); reply.recycle() }
    }
    fun create(name: String, width: Int, height: Int, dpi: Int, surface: Surface): Result<Created> =
        call(VScreenDisplayService.CREATE, { it.writeString(name); it.writeInt(width); it.writeInt(height); it.writeInt(dpi); it.writeInt(0); surface.writeToParcel(it, 0) }) { Created(it.readInt(), it.readInt()) }
    fun list(): Result<List<Existing>> = call(VScreenDisplayService.LIST, {}) { r ->
        List(r.readInt()) {
            val id = r.readInt()
            val name = r.readString()
            Existing(id, name, r.readInt(), r.readInt(), r.readInt(), r.readInt())
        }
    }
    fun setSurface(displayId: Int, surface: Surface): Result<Unit> = call(VScreenDisplayService.SET_SURFACE, { it.writeInt(displayId); surface.writeToParcel(it, 0) }) { }
    fun park(displayId: Int): Result<Unit> = call(VScreenDisplayService.PARK, { it.writeInt(displayId) }) { }
    fun release(displayId: Int): Result<Unit> = call(VScreenDisplayService.RELEASE, { it.writeInt(displayId) }) { }
    fun touch(displayId: Int) { if (binder?.isBinderAlive == true) call(VScreenDisplayService.TOUCH, { it.writeInt(displayId) }) { } }
    fun rotation(displayId: Int): Result<DisplayRotation> = call(VScreenDisplayService.ROTATION, { it.writeInt(displayId) }) { r ->
        DisplayRotation(r.readInt(), r.readInt(), r.readInt())
    }
    fun injectKey(displayId: Int, keyCode: Int, longPress: Boolean = false): Result<Boolean> = call(VScreenDisplayService.INJECT_KEY, { it.writeInt(displayId); it.writeInt(keyCode); it.writeInt(if (longPress) 1 else 0) }) { it.readInt() != 0 }
    fun injectTap(displayId: Int, x: Int, y: Int): Result<Boolean> = injectStroke(displayId, x, y, x, y, 0, 50)
    fun injectStroke(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int = 0): Result<Boolean> = call(VScreenDisplayService.INJECT_DRAG, {
        it.writeInt(displayId); it.writeInt(x1); it.writeInt(y1); it.writeInt(x2); it.writeInt(y2); it.writeInt(durationMs.coerceIn(0, 5000)); it.writeInt(holdMs.coerceIn(0, 5000))
    }) { it.readInt() != 0 }
    fun injectTimedStroke(displayId: Int, xs: FloatArray, ys: FloatArray, timesMs: LongArray): Result<Boolean> =
        call(VScreenDisplayService.INJECT_TIMED_STROKE, {
            it.writeInt(displayId)
            it.writeFloatArray(xs)
            it.writeFloatArray(ys)
            it.writeLongArray(timesMs)
        }) { it.readInt() != 0 }
    fun listTasks(displayId: Int): Result<List<DisplayTask>> = call(VScreenDisplayService.LIST_TASKS, { it.writeInt(displayId) }) { r ->
        List(r.readInt()) { DisplayTask(r.readInt(), r.readString(), r.readInt() != 0, r.readInt(), r.readString()) }
    }
    fun topTaskId(displayId: Int): Result<Int?> = listTasks(displayId).map { rows ->
        (rows.firstOrNull { it.visible && it.activityType !in 2..5 } ?: rows.firstOrNull { it.visible } ?: rows.firstOrNull())?.taskId
    }
    fun displayOfTask(taskId: Int): Result<Int?> = call(VScreenDisplayService.DISPLAY_OF_TASK, { it.writeInt(taskId) }) { it.readInt().takeIf { id -> id >= 0 } }
    fun removeTask(taskId: Int, expectedDisplayId: Int): Result<Boolean> =
        call(VScreenDisplayService.REMOVE_TASK, { it.writeInt(taskId); it.writeInt(expectedDisplayId) }) { it.readInt() != 0 }
    data class FocusedTask(val displayId: Int, val taskId: Int?)
    fun focusedTask(): Result<FocusedTask> = call(VScreenDisplayService.FOCUSED, {}) { r ->
        FocusedTask(r.readInt(), r.readInt().takeIf { id -> id >= 0 })
    }
    fun focusTask(taskId: Int): Result<Boolean> =
        call(VScreenDisplayService.FOCUS_TASK, { it.writeInt(taskId) }) { it.readInt() != 0 }
    fun moveTask(taskId: Int, displayId: Int): Result<Boolean> = call(VScreenDisplayService.MOVE_TASK, { it.writeInt(taskId); it.writeInt(displayId) }) { r ->
        val ok = r.readInt() != 0; val detail = r.readString(); if (!ok) error(detail ?: "Move failed"); true
    }

    fun setAudioMuted(pkg: String, muted: Boolean): Result<Boolean> =
        call(VScreenDisplayService.SET_AUDIO_MUTED, { it.writeString(pkg); it.writeInt(if (muted) 1 else 0) }) { it.readInt() != 0 }

    fun restoreAllAudio(): Result<Boolean> =
        call(VScreenDisplayService.RESTORE_ALL_AUDIO, {}) { it.readInt() != 0 }

    fun isVisibleOnMain(pkg: String): Result<Boolean> =
        call(VScreenDisplayService.IS_VISIBLE_ON_MAIN, { it.writeString(pkg) }) { it.readInt() != 0 }

    fun watchMainScreen(windowMs: Int): Result<Int> =
        call(VScreenDisplayService.WATCH_MAIN_SCREEN, { it.writeInt(windowMs) }) { it.readInt() }

    fun mainArrivals(sinceUptimeMs: Long): Result<MainArrivalsResult> =
        call(VScreenDisplayService.MAIN_ARRIVALS, { it.writeLong(sinceUptimeMs) }) { reply ->
            val b = Bundle.CREATOR.createFromParcel(reply)
            val tasks = b.getIntArray(MainScreenWatch.KEY_TASK) ?: IntArray(0)
            val pkgs = b.getStringArray(MainScreenWatch.KEY_PACKAGE)
            val users = b.getIntArray(MainScreenWatch.KEY_USER)
            val at = b.getLongArray(MainScreenWatch.KEY_AT)
            val from = b.getIntArray(MainScreenWatch.KEY_FROM)
            val same = b.getBooleanArray(MainScreenWatch.KEY_SAME_TASK)
            val standard = b.getBooleanArray(MainScreenWatch.KEY_STANDARD)
            val activity = b.getStringArray(MainScreenWatch.KEY_ACTIVITY)
            val now = b.getIntArray(MainScreenWatch.KEY_NOW)
            val listening = b.getBoolean(MainScreenWatch.KEY_LISTENING, false)
            val list = if (pkgs != null && users != null && at != null && from != null && same != null && standard != null && now != null) {
                tasks.indices.map { i ->
                    MainArrivalRecord(
                        taskId = tasks[i],
                        packageName = pkgs[i],
                        userId = users[i],
                        at = at[i],
                        fromDisplayId = from[i],
                        sameTask = same[i],
                        standard = standard[i],
                        currentDisplayId = now[i],
                        topActivity = activity?.getOrNull(i),
                    )
                }
            } else emptyList()
            MainArrivalsResult(list, listening)
        }

    fun finishDisplay(
        displayId: Int,
        keepPackages: Array<String> = emptyArray(),
        closePackages: Array<String> = emptyArray(),
    ): Result<FinishResult> =
        call(VScreenDisplayService.FINISH_DISPLAY, {
            it.writeInt(displayId)
            it.writeStringArray(keepPackages)
            it.writeStringArray(closePackages)
        }) { reply ->
            val b = Bundle.CREATOR.createFromParcel(reply)
            FinishResult(
                keptPackages = b.getStringArray(AppsAfterTask.KEY_KEPT)?.toList().orEmpty(),
                closedEntries = b.getStringArray(AppsAfterTask.KEY_CLOSED)?.toList().orEmpty(),
                note = b.getString(AppsAfterTask.KEY_NOTE),
            )
        }

    fun activityStarterDump(): Result<String> =
        call(VScreenDisplayService.LAST_START, {}) { it.readString().orEmpty() }

    /** Launches through an argument-vector command, never a shell interpolation. */
    fun launch(displayId: Int, pkg: String?, activity: String? = null, uri: String? = null): Result<Unit> = runCatching {
        require(displayId > 0 && list().getOrThrow().any { it.displayId == displayId }) { "Display is not owned by this service" }
        val cleanPkg = pkg?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPkg != null) {
            require(cleanPkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "Invalid package" }
        }
        val target = when {
            uri != null -> buildList {
                add("-a"); add("android.intent.action.VIEW"); add("-d"); add(uri)
                if (cleanPkg != null) { add("-p"); add(cleanPkg) }
            }
            activity != null -> {
                val p = requireNotNull(cleanPkg) { "Package is required when specifying activity" }
                require('/' !in activity || activity.substringBefore('/') == p) { "Component package does not match" }
                listOf("-n", if ('/' in activity) activity else "$p/$activity")
            }
            else -> {
                val p = requireNotNull(cleanPkg) { "Package or URI is required" }
                val component = app?.packageManager?.getLaunchIntentForPackage(p)?.component?.flattenToShortString()
                    ?: error("No launcher activity for $p")
                listOf("-n", component)
            }
        }
        val argv = arrayOf("start", "-W", "--display", displayId.toString(), "-f", "0x10000000") + target.toTypedArray()
        val output = tryDaemonLaunch(displayId, argv) ?: runLegacyAmStart(argv)
        check(!output.contains("Error") && !output.contains("Status: error")) {
            "Launch failed: ${output.take(500)}"
        }
        var verified = false
        repeat(10) {
            if (!verified) {
                Thread.sleep(300)
                val tasks = listTasks(displayId).getOrThrow()
                verified = if (cleanPkg != null) {
                    VScreenPolicy.hasVisiblePackage(tasks, cleanPkg)
                } else {
                    tasks.any { it.visible && it.activityType !in 2..5 }
                }
            }
        }
        check(verified) { "Launch could not be verified on display $displayId; it may have been redirected" }
    }

    /** Runs `am` inside the Stellar daemon (uid 2000); null when the daemon predates the transaction. */
    private fun tryDaemonLaunch(displayId: Int, argv: Array<String>): String? = try {
        call(VScreenDisplayService.LAUNCH, { p ->
            p.writeInt(displayId); p.writeInt(argv.size); argv.forEach(p::writeString)
        }) { it.readString().orEmpty() }.getOrThrow()
    } catch (unsupported: IllegalStateException) {
        if (unsupported.message?.contains("Unsupported") == true) null else throw unsupported
    }

    /** Fallback for daemons predating the LAUNCH transaction. */
    private fun runLegacyAmStart(argv: Array<String>): String {
        val command: Array<String?> = (listOf("am") + argv).toTypedArray()
        val process = Stellar.newProcess(command, null, null) as Process
        val output = StringBuilder()
        val reader = Thread {
            runCatching { process.inputStream.bufferedReader().useLines { lines -> lines.forEach { output.appendLine(it) } } }
        }.apply { isDaemon = true; start() }
        val errors = StringBuilder()
        val err = Thread {
            runCatching { process.errorStream.bufferedReader().useLines { lines -> lines.forEach { errors.appendLine(it) } } }
        }.apply { isDaemon = true; start() }
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        var exit: Int? = null
        while (exit == null && android.os.SystemClock.elapsedRealtime() < deadline) {
            exit = try { process.exitValue() } catch (_: IllegalThreadStateException) { null } catch (_: IllegalArgumentException) { null }
            if (exit == null) Thread.sleep(50)
        }
        if (exit == null) { process.destroy(); error("Launch timed out") }
        reader.join(1000); err.join(1000)
        return "$output $errors"
    }
}
