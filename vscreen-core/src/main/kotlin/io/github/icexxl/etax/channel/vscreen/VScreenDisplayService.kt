// Adapted from Agent-VScreen, Copyright (c) 2026 kilolonion, MIT License.
// Upstream revision 7e2e01491797848a82bb8bfe611842fb87fb9d10; see assets/licenses/agent-vscreen-MIT.txt.
// Portions adapted from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache License 2.0.
package io.github.icexxl.etax.channel.vscreen

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private fun tr(zh: String, en: String): String =
    if (java.util.Locale.getDefault().language.startsWith("zh")) zh else en

/**
 * [vscreen] Shizuku/Stellar UserService running as the shell user (uid 2000).
 *
 * Raw binder protocol (no AIDL), interface [DESCRIPTOR], protocol version [PROTOCOL] = 11.
 */
@SuppressLint("PrivateApi")
class VScreenDisplayService : Binder {
    private val base: Context?
    private val displays = HashMap<Int, VirtualDisplay>()
    private val meta = HashMap<Int, IntArray>()
    /** Names are advisory: they let the client adopt its own screen, never another app's. */
    private val names = HashMap<Int, String>()
    private val touched = HashMap<Int, Long>()
    private val launchLock = Any()
    private val requestedOrientations = ConcurrentHashMap<Int, Int>()
    private var orientationWatch: VScreenOrientationWatch? = null
    private val kept = HashMap<Int, KeptTask>()
    private val muted = AudioMuteLedger(File("/data/local/tmp/etax_audio_mute_${Process.myUid()}.txt"))
    private val mainWatch by lazy { MainScreenWatch(::atmService, ::taskRows) }

    @Volatile private var myUser = 0
    @Volatile private var reaperStarted = false

    private fun startReaper() {
        if (reaperStarted) return
        reaperStarted = true
        Thread {
            while (true) {
                Thread.sleep(60_000)
                val now = SystemClock.elapsedRealtime()
                val stale = synchronized(displays) { touched.filter { now - it.value > ORPHAN_MS }.keys.toList() }
                for (id in stale) {
                    releaseDisplay(id)
                }
            }
        }.apply { isDaemon = true; name = "vscreen-reaper" }.start()
    }

    constructor() : super() {
        base = null
        initService()
    }

    constructor(context: Context) : super() {
        base = context
        initService()
    }

    private fun initService() {
        Thread {
            runCatching { recoverMuted() }.onFailure { Log.w(TAG, "recoverMuted failed", it) }
        }.apply { isDaemon = true; name = "vscreen-audio-recover" }.start()
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val caller = Binder.getCallingUid()
        if (caller != Process.myUid() && caller != appUidFor(caller)) {
            throw SecurityException("Invalid caller")
        }
        myUser = caller / PER_USER_RANGE
        if (code == DESTROY_CODE) {
            releaseAllResources()
            System.exit(0)
            return true
        }
        if (code !in CREATE..LAST_START) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val out = reply ?: return true
        try {
            when (code) {
                CREATE -> {
                    val name = data.readString() ?: "etax-vscreen"
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val requested = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val vd = create(name, w, h, dpi, requested, surface)
                    val id = vd.display.displayId
                    synchronized(displays) {
                        displays[id] = vd
                        meta[id] = intArrayOf(w, h, dpi, lastFlags)
                        names[id] = name
                        touched[id] = SystemClock.elapsedRealtime()
                    }
                    setFullscreenWindowingMode(id)
                    ensureOrientationWatch()
                    startReaper()
                    out.writeInt(0); out.writeInt(id); out.writeInt(lastFlags)
                }
                RELEASE -> {
                    val id = data.readInt()
                    releaseDisplay(id)
                    out.writeInt(0)
                }
                PING -> { out.writeInt(0); out.writeInt(Process.myUid()) }
                INJECT_KEY -> {
                    val id = data.readInt(); val key = data.readInt(); val longPress = data.readInt() != 0
                    requireOwned(id)
                    val ok = injectKey(id, key, longPress)
                    out.writeInt(0); out.writeInt(if (ok) 1 else 0)
                }
                INJECT_DRAG -> {
                    val id = data.readInt()
                    val x1 = data.readInt(); val y1 = data.readInt(); val x2 = data.readInt(); val y2 = data.readInt()
                    val dur = data.readInt(); val hold = data.readInt()
                    requireOwned(id)
                    val ok = injectDrag(id, x1, y1, x2, y2, dur, hold)
                    out.writeInt(0); out.writeInt(if (ok) 1 else 0)
                }
                LIST -> {
                    val snap = synchronized(displays) {
                        meta.map { (id, m) -> Triple(id, names[id], m.copyOf()) }
                    }
                    out.writeInt(0); out.writeInt(snap.size)
                    for ((id, name, m) in snap) {
                        out.writeInt(id); out.writeString(name); m.forEach { out.writeInt(it) }
                    }
                }
                SET_SURFACE -> {
                    val id = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val vd = synchronized(displays) { touched[id] = SystemClock.elapsedRealtime(); displays[id] }
                        ?: throw IllegalStateException("display $id not found")
                    vd.surface = surface
                    out.writeInt(0)
                }
                TOUCH -> {
                    val id = data.readInt()
                    synchronized(displays) { if (displays.containsKey(id)) touched[id] = SystemClock.elapsedRealtime() }
                    out.writeInt(0)
                }
                PARK -> {
                    val id = data.readInt()
                    val vd = synchronized(displays) { touched[id] = SystemClock.elapsedRealtime(); displays[id] }
                        ?: throw IllegalStateException("display $id not found")
                    vd.surface = null
                    out.writeInt(0)
                }
                ROTATION -> {
                    val id = data.readInt()
                    val disp = displayManager().getDisplay(id) ?: throw IllegalStateException("display $id not found")
                    val pt = android.graphics.Point()
                    @Suppress("DEPRECATION") disp.getRealSize(pt)
                    out.writeInt(0); out.writeInt(disp.rotation); out.writeInt(pt.x); out.writeInt(pt.y)
                }
                POINTER -> {
                    val id = data.readInt(); val op = data.readInt(); val pid = data.readInt()
                    val x = data.readFloat(); val y = data.readFloat()
                    requireOwned(id)
                    synchronized(displays) { if (displays.containsKey(id)) touched[id] = SystemClock.elapsedRealtime() }
                    val okp = pointer(id, op, pid, x, y)
                    out.writeInt(0); out.writeInt(if (okp) 1 else 0); out.writeInt(synchronized(fingers) { fingers[id]?.list?.size ?: 0 })
                }
                DISPLAY_OF_TASK -> {
                    val taskId = data.readInt()
                    val root = rootTasks().firstOrNull { it.children.any { child -> child.first == taskId } }
                    out.writeInt(0); out.writeInt(root?.displayId ?: -1)
                }
                REMOVE_TASK -> {
                    val taskId = data.readInt(); val expected = data.readInt()
                    val on = runCatching { rootTasks().firstOrNull { taskId in it.children.map { c -> c.first } }?.displayId }.getOrNull()
                    val okRemove = on != null && on == expected && removeTask(taskId)
                    out.writeInt(0); out.writeInt(if (okRemove) 1 else 0)
                }
                LIST_TASKS -> {
                    val id = data.readInt()
                    val all = rootTasks()
                    if (all.isNotEmpty() && all.all { it.displayId < 0 }) error(tr("系统任务列表里没有 displayId", "The system task list has no displayId"))
                    val roots = all.filter { it.displayId == id }
                    val rows = roots.flatMap { r -> r.children.mapIndexed { i, c -> listOf(c.first, c.second, if (r.visible) 1 else 0, r.type, if (i == 0) r.top else null) } }
                    out.writeInt(0); out.writeInt(rows.size)
                    rows.forEach { row ->
                        out.writeInt(row[0] as Int); out.writeString(row[1] as String?); out.writeInt(row[2] as Int)
                        out.writeInt(row[3] as Int); out.writeString(row[4] as String?)
                    }
                }
                FOCUSED -> {
                    val f = runCatching { focusedRoot() }.getOrNull()
                    out.writeInt(0); out.writeInt(f?.first ?: -1); out.writeInt(f?.second ?: -1)
                }
                FOCUS_TASK -> {
                    val taskId = data.readInt()
                    val r = runCatching {
                        val a = atmService()
                        a.javaClass.getMethod("setFocusedTask", Int::class.javaPrimitiveType).invoke(a, taskId); true
                    }.getOrDefault(false)
                    out.writeInt(0); out.writeInt(if (r) 1 else 0)
                }
                LAUNCH -> {
                    val id = data.readInt()
                    val argc = data.readInt()
                    val argv = Array(argc.coerceIn(0, 16)) { data.readString() ?: "" }
                    requireOwned(id)
                    synchronized(displays) { touched[id] = SystemClock.elapsedRealtime() }
                    out.writeInt(0); out.writeString(launchWithKeepResume(id, argv))
                }
                MOVE_TASK -> {
                    val taskId = data.readInt(); val target = data.readInt()
                    val source = rootTasks().firstOrNull { it.children.any { child -> child.first == taskId } }?.displayId
                        ?: error("Task $taskId not found")
                    require(VScreenPolicy.allowsMove(source, target, synchronized(displays) { displays.keys.toSet() })) {
                        "Task move must be between an owned display and the main display"
                    }
                    val r = runCatching { moveTask(taskId, target) }
                    val e = r.exceptionOrNull()?.let { (it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it }
                    out.writeInt(0); out.writeInt(if (r.isSuccess) 1 else 0)
                    out.writeString(e?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "")
                }
                SET_AUDIO_MUTED -> {
                    val pkg = data.readString().orEmpty()
                    val shouldMute = data.readInt() != 0
                    val okAudio = setAudioMuted(pkg, shouldMute)
                    out.writeInt(0); out.writeInt(if (okAudio) 1 else 0)
                }
                RESTORE_ALL_AUDIO -> {
                    val okAll = recoverMuted()
                    out.writeInt(0); out.writeInt(if (okAll) 1 else 0)
                }
                IS_VISIBLE_ON_MAIN -> {
                    val pkg = data.readString().orEmpty()
                    val vis = runCatching { inUseOnMainScreen(pkg, myUser) }.getOrDefault(true)
                    out.writeInt(0); out.writeInt(if (vis) 1 else 0)
                }
                WATCH_MAIN_SCREEN -> {
                    val windowMs = data.readInt()
                    val top = runCatching { mainWatch.watch(windowMs) }.getOrDefault(-1)
                    out.writeInt(0); out.writeInt(top)
                }
                MAIN_ARRIVALS -> {
                    val since = data.readLong()
                    val bundle = runCatching { mainWatch.arrivals(since) }.getOrNull() ?: Bundle()
                    out.writeInt(0); bundle.writeToParcel(out, 0)
                }
                FINISH_DISPLAY -> {
                    val id = data.readInt()
                    val keep = data.createStringArray()
                    val close = data.createStringArray()
                    val bundle = finishDisplay(id, keep, close) ?: Bundle()
                    out.writeInt(0); bundle.writeToParcel(out, 0)
                }
                INJECT_TIMED_STROKE -> {
                    val id = data.readInt()
                    val xs = data.createFloatArray() ?: FloatArray(0)
                    val ys = data.createFloatArray() ?: FloatArray(0)
                    val ts = data.createLongArray() ?: LongArray(0)
                    requireOwned(id)
                    synchronized(displays) { touched[id] = SystemClock.elapsedRealtime() }
                    val okStroke = injectTimedStroke(id, xs, ys, ts)
                    out.writeInt(0); out.writeInt(if (okStroke) 1 else 0)
                }
                LAST_START -> {
                    val res = runCommand(listOf("/system/bin/dumpsys", "activity", "starter"), timeoutSec = 3)
                    out.writeInt(0)
                    out.writeString(if (res.first == 0) res.second else "")
                }
            }
        } catch (t: Throwable) {
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            out.writeInt(1); out.writeString("${cause.javaClass.simpleName}: ${cause.message}")
        }
        return true
    }

    private fun releaseDisplay(displayId: Int) {
        val (vd, watch) = synchronized(displays) {
            meta.remove(displayId)
            names.remove(displayId)
            touched.remove(displayId)
            val removed = displays.remove(displayId)
            val deadWatch = if (displays.isEmpty()) orientationWatch.also { orientationWatch = null } else null
            removed to deadWatch
        }
        watch?.close()
        if (watch != null) requestedOrientations.clear()
        runCatching { vd?.release() }
    }

    private fun releaseAllResources() {
        runCatching { recoverMuted() }
        val (all, watch) = synchronized(displays) {
            meta.clear()
            names.clear()
            touched.clear()
            displays.values.toList().also { displays.clear() } to orientationWatch.also { orientationWatch = null }
        }
        watch?.close()
        requestedOrientations.clear()
        runCatching { mainWatch.close() }
        all.forEach { runCatching { it.release() } }
    }

    private fun ownDisplay(displayId: Int): Boolean = synchronized(displays) { displayId in displays }

    private fun hostPackage(): String =
        base?.packageName?.takeIf { it.isNotBlank() && it != "android" } ?: HOST_APPLICATION_ID

    private fun serviceContext(): Context = base ?: systemContext()

    /** Cached per Android user; each transaction used to reflect into ApplicationInfo. */
    private val appUidCache = HashMap<Int, Int>()

    private fun appUidFor(callerUid: Int): Int {
        val userId = callerUid / PER_USER_RANGE
        synchronized(appUidCache) {
            appUidCache[userId]?.let { return it }
            val pm = serviceContext().packageManager
            val hostPackage = hostPackage()
            val info = if (userId == 0) pm.getApplicationInfo(hostPackage, 0) else {
                pm.javaClass.getMethod(
                    "getApplicationInfoAsUser",
                    String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                ).invoke(pm, hostPackage, 0, userId) as ApplicationInfo
            }
            appUidCache[userId] = info.uid
            return info.uid
        }
    }

    private fun requireOwned(id: Int) {
        require(id > 0 && synchronized(displays) { displays.containsKey(id) }) { "Display is not owned by this service" }
    }

    @Volatile private var lastFlags = 0

    // ── input injection ───────────────────────────────────────────────────

    private val injector: Pair<Any, java.lang.reflect.Method> by lazy {
        val im = runCatching {
            Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
        }.getOrNull() ?: android.hardware.input.InputManager::class.java.getMethod("getInstance").invoke(null)
        val m = im!!.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        im to m
    }
    private val targetedInjector: java.lang.reflect.Method? by lazy {
        runCatching {
            injector.first.javaClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
    }
    private val setDisplayId: java.lang.reflect.Method by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    private fun inject(event: InputEvent, displayId: Int, mode: Int = INJECT_MODE_ASYNC): Boolean {
        setDisplayId.invoke(event, displayId)
        return injector.second.invoke(injector.first, event, mode) as Boolean
    }

    private fun injectTo(event: InputEvent, displayId: Int, targetUid: Int): Boolean {
        val method = targetedInjector ?: return false
        return runCatching {
            setDisplayId.invoke(event, displayId)
            method.invoke(injector.first, event, INJECT_MODE_WAIT_FOR_FINISH, targetUid) as Boolean
        }.getOrDefault(false)
    }

    private fun topTaskUid(displayId: Int): Int? = try {
        if (Build.VERSION.SDK_INT < 33) return null
        val t = rawTasksOn(displayId).firstOrNull() ?: return null
        val top = pub(t, "topActivity") as? ComponentName
        val pkg = top?.packageName ?: (pub(t, "baseActivity") as? ComponentName)?.packageName ?: return null
        val user = (pub(t, "userId") as? Int) ?: myUser
        val pm = serviceContext().packageManager
        (pm.javaClass.getMethod("getPackageUidAsUser", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(pm, pkg, 0, user) as Int).takeIf { it >= 0 }
    } catch (_: Throwable) {
        null
    }

    private inline fun sendPair(down: () -> Boolean, up: () -> Boolean, fallback: () -> Boolean): Boolean {
        if (!down()) return fallback()
        return up() || up()
    }

    private fun injectKey(displayId: Int, code: Int, longPress: Boolean): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
            0, InputDevice.SOURCE_KEYBOARD)
        val uid = topTaskUid(displayId)
        if (longPress) {
            var ok = if (uid != null) injectTo(down, displayId, uid) else inject(down, displayId, INJECT_MODE_WAIT_FOR_RESULT)
            if (!ok) ok = inject(down, displayId, INJECT_MODE_WAIT_FOR_RESULT)
            if (!ok) {
                return runCommand(listOf("/system/bin/input", "-d", "$displayId", "keyevent", "--longpress", "$code")).first == 0
            }
            Thread.sleep(600)
            val repeat = KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, 1, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_LONG_PRESS, InputDevice.SOURCE_KEYBOARD)
            if (uid != null) injectTo(repeat, displayId, uid) else inject(repeat, displayId, INJECT_MODE_ASYNC)
            val up = KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
            return if (uid != null) injectTo(up, displayId, uid) || inject(up, displayId, INJECT_MODE_WAIT_FOR_RESULT)
            else inject(up, displayId, INJECT_MODE_WAIT_FOR_RESULT)
        }
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        fun shellFallback() = runCommand(listOf("/system/bin/input", "-d", "$displayId", "keyevent", "$code")).first == 0
        return if (uid != null) {
            sendPair({ injectTo(down, displayId, uid) }, { injectTo(up, displayId, uid) }) {
                sendPair({ inject(down, displayId, INJECT_MODE_WAIT_FOR_RESULT) }, { inject(up, displayId, INJECT_MODE_WAIT_FOR_RESULT) }, ::shellFallback)
            }
        } else {
            sendPair({ inject(down, displayId, INJECT_MODE_WAIT_FOR_RESULT) }, { inject(up, displayId, INJECT_MODE_WAIT_FOR_RESULT) }, ::shellFallback)
        }
    }

    private fun motion(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f })
        return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, 0, 1f, 1f,
            0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun motion(downTime: Long, action: Int, x: Float, y: Float): MotionEvent =
        motion(downTime, SystemClock.uptimeMillis(), action, x, y)

    private fun injectDrag(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int): Boolean {
        val downTime = SystemClock.uptimeMillis()
        var ok = true
        fun send(action: Int, x: Float, y: Float) {
            val e = motion(downTime, action, x, y)
            ok = inject(e, displayId) && ok
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat())
        var lastX = x1.toFloat(); var lastY = y1.toFloat()
        try {
            if (x1 != x2 || y1 != y2) {
                val steps = (durationMs / 12).coerceIn(4, 400)
                for (i in 1..steps) {
                    Thread.sleep((durationMs / steps).toLong().coerceAtLeast(1))
                    val t = i.toFloat() / steps
                    val e = if (t < 0.5f) 2 * t * t else 1 - (-2 * t + 2) * (-2 * t + 2) / 2
                    lastX = x1 + (x2 - x1) * e; lastY = y1 + (y2 - y1) * e
                    send(MotionEvent.ACTION_MOVE, lastX, lastY)
                }
            }
            var held = 0
            while (held < holdMs) {
                val step = minOf(16, holdMs - held)
                Thread.sleep(step.toLong()); held += step
                if (x1 != x2 || y1 != y2) send(MotionEvent.ACTION_MOVE, x2.toFloat(), y2.toFloat())
            }
            lastX = x2.toFloat(); lastY = y2.toFloat()
        } finally {
            val up = motion(downTime, MotionEvent.ACTION_UP, lastX, lastY)
            val sent = runCatching { inject(up, displayId, INJECT_MODE_WAIT_FOR_RESULT) }.getOrDefault(false) ||
                runCatching { inject(up, displayId, INJECT_MODE_ASYNC) }.getOrDefault(false)
            up.recycle()
            ok = sent && ok
        }
        return ok
    }

    private fun injectTimedStroke(displayId: Int, xs: FloatArray, ys: FloatArray, times: LongArray): Boolean {
        val n = times.size
        if (n < 2 || n > STROKE_MAX_POINTS || xs.size != n || ys.size != n || times[0] != 0L ||
            times.last() > STROKE_MAX_MS || (1 until n).any { times[it] < times[it - 1] }
        ) return false
        val down = SystemClock.uptimeMillis()
        fun send(i: Int, action: Int, mode: Int = INJECT_MODE_ASYNC): Boolean {
            val wait = down + times[i] - SystemClock.uptimeMillis()
            if (wait > 0) SystemClock.sleep(wait)
            val e = motion(down, down + times[i], action, xs[i], ys[i])
            return try { inject(e, displayId, mode) } finally { e.recycle() }
        }
        if (!send(0, MotionEvent.ACTION_DOWN)) return false
        var upSent = false
        try {
            for (i in 1 until n - 1) send(i, MotionEvent.ACTION_MOVE)
            if (n >= 2) {
                send(n - 1, MotionEvent.ACTION_MOVE)
            }
            upSent = send(n - 1, MotionEvent.ACTION_UP, INJECT_MODE_WAIT_FOR_RESULT) ||
                send(n - 1, MotionEvent.ACTION_UP, INJECT_MODE_ASYNC)
        } finally {
            if (!upSent) {
                val fallbackUp = motion(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, xs[n - 1], ys[n - 1])
                runCatching {
                    inject(fallbackUp, displayId, INJECT_MODE_WAIT_FOR_RESULT) ||
                        inject(fallbackUp, displayId, INJECT_MODE_ASYNC)
                }
                fallbackUp.recycle()
            }
        }
        return upSent
    }

    // ── held fingers (multi-touch across calls) ──────────────────────────────

    private class Finger(val id: Int, var x: Float, var y: Float)
    private class Gesture(val downTime: Long) { val list = ArrayList<Finger>(); var lastMs = SystemClock.uptimeMillis() }
    private val fingers = HashMap<Int, Gesture>()
    @Volatile private var fingerWatch = false

    private fun multi(g: Gesture, action: Int): MotionEvent {
        val n = g.list.size
        val props = Array(n) { i -> MotionEvent.PointerProperties().apply { id = g.list[i].id; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(n) { i -> MotionEvent.PointerCoords().apply { x = g.list[i].x; y = g.list[i].y; pressure = 1f; size = 1f } }
        return MotionEvent.obtain(g.downTime, SystemClock.uptimeMillis(), action, n, props, coords, 0, 0, 1f, 1f,
            0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun pointer(displayId: Int, op: Int, pid: Int, x: Float, y: Float): Boolean = synchronized(fingers) {
        fun send(g: Gesture, action: Int, mode: Int = 0): Boolean {
            val e = multi(g, action); g.lastMs = SystemClock.uptimeMillis()
            return try { inject(e, displayId, mode) } finally { e.recycle() }
        }
        when (op) {
            0 -> {
                val g = fingers[displayId]
                if (g == null) {
                    val ng = Gesture(SystemClock.uptimeMillis()).also { it.list += Finger(pid, x, y) }
                    fingers[displayId] = ng
                    startFingerWatch()
                    send(ng, MotionEvent.ACTION_DOWN)
                } else {
                    g.list.firstOrNull { it.id == pid }?.let { it.x = x; it.y = y; return@synchronized send(g, MotionEvent.ACTION_MOVE) }
                    g.list += Finger(pid, x, y)
                    val idx = g.list.size - 1
                    send(g, MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
                }
            }
            1 -> {
                val g = fingers[displayId] ?: return@synchronized false
                val f = g.list.firstOrNull { it.id == pid } ?: return@synchronized false
                f.x = x; f.y = y
                send(g, MotionEvent.ACTION_MOVE)
            }
            2 -> {
                val g = fingers[displayId] ?: return@synchronized false
                val idx = g.list.indexOfFirst { it.id == pid }
                if (idx < 0) return@synchronized false
                if (x >= 0 && y >= 0) { g.list[idx].x = x; g.list[idx].y = y }
                if (g.list.size == 1) {
                    send(g, MotionEvent.ACTION_UP, 1).also { fingers.remove(displayId) }
                } else {
                    send(g, MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)).also { g.list.removeAt(idx) }
                }
            }
            else -> liftAll(displayId)
        }
    }

    private fun liftAll(displayId: Int): Boolean {
        val g = fingers[displayId] ?: return true
        var ok = true
        while (g.list.size > 1) {
            val idx = g.list.size - 1
            val e = multi(g, MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
            ok = runCatching { inject(e, displayId) }.getOrDefault(false) && ok; e.recycle()
            g.list.removeAt(idx)
        }
        if (g.list.isNotEmpty()) {
            val e = multi(g, MotionEvent.ACTION_UP)
            ok = runCatching { inject(e, displayId, 1) }.getOrDefault(false) && ok; e.recycle()
        }
        fingers.remove(displayId)
        return ok
    }

    private fun startFingerWatch() {
        if (fingerWatch) return
        fingerWatch = true
        Thread {
            while (true) {
                runCatching { Thread.sleep(1_000) }
                synchronized(fingers) {
                    val now = SystemClock.uptimeMillis()
                    fingers.entries.filter { now - it.value.lastMs > FINGER_MAX_IDLE_MS }.map { it.key }.forEach { liftAll(it) }
                }
            }
        }.apply { isDaemon = true; name = "vscreen-fingers" }.start()
    }

    // ── audio mute & ledger ────────────────────────────────────────────────

    private fun hasLauncherOrUserApp(packageName: String): Boolean {
        if (packageName == hostPackage() || packageName == "android" || packageName == "com.android.systemui") return false
        val pm = serviceContext().packageManager
        val info = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull() ?: return true
        val isSystem = (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        if (!isSystem) return true
        return runCatching { pm.getLaunchIntentForPackage(packageName) != null }.getOrDefault(true)
    }

    private fun appops(verb: String, packageName: String, user: Int?, mode: String? = null): Pair<Int, String> {
        val u = (user ?: myUser).toString()
        val argv = if (mode == null) listOf("/system/bin/cmd", "appops", verb, "--user", u, packageName, "PLAY_AUDIO")
        else listOf("/system/bin/cmd", "appops", verb, "--user", u, packageName, "PLAY_AUDIO", mode)
        return runCommand(argv)
    }

    private fun restoreAudioMode(packageName: String, user: Int?, mode: String): Boolean {
        if (appops("set", packageName, user, mode).first == 0) return true
        val (code, output) = appops("get", packageName, user)
        return code == 0 && AudioMuteLedger.readMode(output) == mode
    }

    private fun writeRecordedAudio(key: String, mode: String): Boolean {
        val (pkg, user) = AppAudioKey.parse(key) ?: return true
        return restoreAudioMode(pkg, user, mode)
    }

    private fun setAudioMuted(packageName: String, shouldMute: Boolean): Boolean = synchronized(muted) {
        if (!PACKAGE_RE.matches(packageName)) return false
        val key = AppAudioKey.of(packageName, null)
        if (shouldMute) {
            if (!hasLauncherOrUserApp(packageName)) return false
            if (runCatching { inUseOnMainScreen(packageName, myUser) }.getOrDefault(true)) return false
            if (!muted.contains(key)) {
                val (code, out) = appops("get", packageName, null)
                if (code != 0) return false
                muted.put(key, AudioMuteLedger.parsePlayAudioMode(out))
            }
            appops("set", packageName, null, AudioMuteLedger.MUTED_MODE).first == 0
        } else {
            val ok = restoreAudioMode(packageName, null, AudioMuteLedger.restoreMode(muted[key]))
            if (ok) muted.remove(key)
            ok
        }
    }

    private fun recoverMuted(): Boolean = synchronized(muted) {
        muted.restoreAll(::writeRecordedAudio)
    }

    // ── task & display management ──────────────────────────────────────────

    private fun atmService(): Any = runCatching {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
    }.getOrNull() ?: Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!

    private class Root(val displayId: Int, val children: List<Pair<Int, String?>>, val visible: Boolean, val type: Int, val top: String?)

    private fun pub(o: Any, name: String): Any? = runCatching { o.javaClass.getField(name).get(o) }.getOrNull()

    private fun rootOf(o: Any): Root {
        val disp = (pub(o, "displayId") as? Int) ?: -1
        val ids = (pub(o, "childTaskIds") ?: pub(o, "taskIds")) as? IntArray ?: IntArray(0)
        @Suppress("UNCHECKED_CAST")
        val names = (pub(o, "childTaskNames") ?: pub(o, "taskNames")) as? Array<String?> ?: emptyArray()
        val ownId = pub(o, "taskId") as? Int
        val kids = if (ids.isNotEmpty()) ids.mapIndexed { i, t -> t to names.getOrNull(i) }
        else listOfNotNull(ownId?.let { it to (pub(o, "baseActivity") as? ComponentName)?.flattenToShortString() })
        val type = runCatching { o.javaClass.getMethod("getActivityType").invoke(o) as Int }.getOrElse {
            runCatching {
                val cfg = pub(o, "configuration") as android.content.res.Configuration
                val wc = cfg.javaClass.getField("windowConfiguration").get(cfg)
                wc.javaClass.getMethod("getActivityType").invoke(wc) as Int
            }.getOrDefault(0)
        }
        val top = (pub(o, "topActivity") as? ComponentName)?.flattenToShortString()
        return Root(disp, kids, (pub(o, "visible") as? Boolean) ?: false, type, top)
    }

    private fun rootTasks(): List<Root> {
        val a = atmService()
        val list = runCatching { a.javaClass.getMethod("getAllRootTaskInfos").invoke(a) }
            .getOrElse { a.javaClass.getMethod("getAllStackInfos").invoke(a) } as List<*>
        return list.filterNotNull().map { rootOf(it) }
    }

    private fun rawAllTasks(): List<Any> {
        val a = atmService()
        val methods = a.javaClass.methods.filter { it.name == "getTasks" }
        val withDisplay = methods.firstOrNull { it.parameterTypes.size == 4 }
        val tasks = if (withDisplay != null) {
            withDisplay.invoke(a, MAX_TASKS, false, false, Display.INVALID_DISPLAY)
        } else {
            methods.first { it.parameterTypes.size == 3 }.invoke(a, MAX_TASKS, false, false)
        } as List<*>
        return tasks.filterNotNull()
    }

    private fun rawTasksOn(displayId: Int): List<Any> {
        val a = atmService()
        val methods = a.javaClass.methods.filter { it.name == "getTasks" }
        val withDisplay = methods.firstOrNull { it.parameterTypes.size == 4 }
        val tasks = if (withDisplay != null) {
            withDisplay.invoke(a, MAX_TASKS, false, false, displayId)
        } else {
            methods.first { it.parameterTypes.size == 3 }.invoke(a, MAX_TASKS, false, false)
        } as List<*>
        val displayField = TASK_INFO.getField("displayId")
        return tasks.filterNotNull().filter { displayField.getInt(it) == displayId }
    }

    private fun rawTask(taskId: Int): Any? {
        val idField = TASK_INFO.getField("taskId")
        return rawAllTasks().firstOrNull { idField.getInt(it) == taskId }
    }

    private fun packagesOf(task: Any): List<String> =
        listOf("topActivity", "baseActivity")
            .mapNotNull { (runCatching { TASK_INFO.getField(it).get(task) }.getOrNull() as? ComponentName)?.packageName }

    private fun isCopy(task: Any, packageName: String, userId: Int?): Boolean {
        val taskUser = runCatching { TASK_INFO.getField("userId").getInt(task) }.getOrNull()
        return packageName in packagesOf(task) && (userId == null || taskUser == null || taskUser == userId)
    }

    private fun inUseOnMainScreen(packageName: String, userId: Int? = null): Boolean {
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        return rawTasksOn(Display.DEFAULT_DISPLAY).withIndex().any { (index, task) ->
            isCopy(task, packageName, userId) && (visibleField?.getBoolean(task) ?: (index == 0))
        }
    }

    private fun taskRows(): List<MainScreenLog.Task> {
        val id = TASK_INFO.getField("taskId")
        val display = TASK_INFO.getField("displayId")
        val user = runCatching { TASK_INFO.getField("userId") }.getOrNull()
        val type = runCatching { TASK_INFO.getField("topActivityType") }.getOrNull()
        return rawAllTasks().map { t ->
            val top = TASK_INFO.getField("topActivity").get(t) as? ComponentName
            MainScreenLog.Task(
                taskId = id.getInt(t),
                displayId = display.getInt(t),
                packageName = top?.packageName ?: (TASK_INFO.getField("baseActivity").get(t) as? ComponentName)?.packageName,
                userId = user?.getInt(t) ?: -1,
                topActivity = top?.className,
                standard = type?.getInt(t)?.let { it == ACTIVITY_TYPE_UNDEFINED || it == ACTIVITY_TYPE_STANDARD } ?: true,
            )
        }
    }

    private fun focusedRoot(): Pair<Int, Int>? {
        val a = atmService()
        val o = runCatching { a.javaClass.getMethod("getFocusedRootTaskInfo").invoke(a) }
            .getOrElse { a.javaClass.getMethod("getFocusedStackInfo").invoke(a) } ?: return null
        val r = rootOf(o)
        return r.displayId to (r.children.firstOrNull()?.first ?: -1)
    }

    private fun removeTask(taskId: Int): Boolean = try {
        val a = atmService()
        a.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType).invoke(a, taskId) as Boolean
    } catch (_: Throwable) {
        runCommand(listOf("/system/bin/am", "stack", "remove", "$taskId")).first == 0
    }

    private fun moveTask(taskId: Int, displayId: Int) {
        val atm = atmService()
        val ip = Int::class.javaPrimitiveType
        val m = runCatching { atm.javaClass.getMethod("moveRootTaskToDisplay", ip, ip) }.getOrNull()
            ?: atm.javaClass.getMethod("moveStackToDisplay", ip, ip)
        val root = runCatching { rootIdOf(taskId) }.getOrNull()
        val ids = listOfNotNull(root, taskId).distinct()
        var last: Throwable? = null
        for (id in ids) {
            try { m.invoke(atm, id, displayId); return } catch (t: Throwable) { last = t }
        }
        val e = (last as? java.lang.reflect.InvocationTargetException)?.targetException ?: last
        throw IllegalStateException("tried root ${ids.joinToString("/")}: ${e?.javaClass?.simpleName}: ${e?.message}")
    }

    private fun moveRoot(taskId: Int, displayId: Int): Boolean =
        runCatching { moveTask(taskId, displayId); true }.getOrDefault(false)

    // ── kept tasks & finishDisplay ─────────────────────────────────────────

    private class Sorting(
        val moved: MutableList<AppsAfterTask.Fate>,
        val closed: MutableList<String>,
        val notes: MutableSet<String>,
        val hidden: Set<Int>,
    )

    private enum class Behind { OK, HIDDEN, UNSUPPORTED }

    private fun playingUids(): Map<Int, Set<String>>? {
        val uids = runCatching {
            val configs = serviceContext().getSystemService(AudioManager::class.java).activePlaybackConfigurations
            val uidOf = AudioPlaybackConfiguration::class.java.getMethod("getClientUid")
            val stateOf = AudioPlaybackConfiguration::class.java.getMethod("getPlayerState")
            val rows = configs.map { (uidOf.invoke(it) as Int) to (stateOf.invoke(it) as Int) }
            if (rows.any { it.first < 0 }) null
            else rows.filter { it.second == AppsAfterTask.PLAYER_STATE_STARTED }.map { it.first }.toSet()
        }.getOrNull()
            ?: runCommand(listOf("/system/bin/dumpsys", "audio"), timeoutSec = 4)
                .takeIf { it.first == 0 }?.second?.let(AppsAfterTask::playingUids)
            ?: return null
        return uids.associateWith { uid ->
            runCatching { serviceContext().packageManager.getPackagesForUid(uid)?.toSet() }.getOrNull().orEmpty()
        }
    }

    private fun playingIn(task: Any, playing: Map<Int, Set<String>>?): Boolean? {
        playing ?: return null
        val user = runCatching { TASK_INFO.getField("userId").getInt(task) }.getOrNull()
        val pkgs = packagesOf(task)
        return playing.any { (uid, owners) -> (user == null || uid / PER_USER_RANGE == user) && pkgs.any { it in owners } }
    }

    private fun afterTaskRow(t: Any, playing: Map<Int, Set<String>>?): AppsAfterTask.Task {
        val user = runCatching { TASK_INFO.getField("userId").getInt(t) }.getOrDefault(myUser)
        val pkgs = packagesOf(t).distinct()
        val type = runCatching { TASK_INFO.getField("topActivityType").getInt(t) }.getOrNull()
        return AppsAfterTask.Task(
            id = TASK_INFO.getField("taskId").getInt(t),
            keys = pkgs.map { AppsAfterTask.keyOf(it, user, myUser) },
            standard = type == null || type == ACTIVITY_TYPE_UNDEFINED || type == ACTIVITY_TYPE_STANDARD,
            own = pkgs.any { it == hostPackage() },
            playing = playingIn(t, playing),
            muted = synchronized(muted) { pkgs.any { muted.contains(AppsAfterTask.keyOf(it, user, myUser)) } },
        )
    }

    private fun transact(build: (Any) -> Unit): Boolean = try {
        val wct = WCT.getConstructor().newInstance()
        build(wct)
        val controller = atmService().javaClass.getMethod("getWindowOrganizerController").invoke(atmService())!!
        controller.javaClass.methods.first { it.name == "applyTransaction" && it.parameterTypes.size == 1 }
            .invoke(controller, wct)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "window container transaction failed", t)
        false
    }

    private fun wctCall(wct: Any, method: String, token: Any, flag: Boolean) {
        WCT.getMethod(method, Class.forName("android.window.WindowContainerToken"), Boolean::class.javaPrimitiveType)
            .invoke(wct, token, flag)
    }

    private fun keepBehind(row: Any): Behind {
        val id = TASK_INFO.getField("taskId").getInt(row)
        val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull() ?: return Behind.UNSUPPORTED
        if (!transact { wct -> wctCall(wct, "setHidden", token, true) }) return Behind.UNSUPPORTED
        if (!moveRoot(id, Display.DEFAULT_DISPLAY)) {
            transact { wct -> wctCall(wct, "setHidden", token, false) }
            return Behind.UNSUPPORTED
        }
        val placed = transact { wct ->
            wctCall(wct, "reorder", token, false)
            wctCall(wct, "setHidden", token, false)
        }
        if (placed) return Behind.OK
        if (transact { wct -> wctCall(wct, "setHidden", token, false) }) return Behind.OK
        return Behind.HIDDEN
    }

    private fun seenOnMain(ids: Set<Int>): List<SettleBehind.Seen> {
        if (ids.isEmpty()) return emptyList()
        val idField = TASK_INFO.getField("taskId")
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        return rawTasksOn(Display.DEFAULT_DISPLAY).withIndex().mapNotNull { (index, row) ->
            val id = idField.getInt(row)
            if (id !in ids) null else SettleBehind.Seen(id, onMain = true, visible = visibleField?.getBoolean(row) ?: (index == 0))
        }
    }

    private fun sendToBack(ids: Set<Int>) {
        val idField = TASK_INFO.getField("taskId")
        for (row in rawTasksOn(Display.DEFAULT_DISPLAY)) {
            val id = idField.getInt(row)
            if (id !in ids) continue
            val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull() ?: continue
            transact { wct -> wctCall(wct, "reorder", token, false) }
        }
    }

    private fun settleBehind(moved: Set<Int>): SettleBehind.Plan.Done? = try {
        if (moved.isEmpty()) return SettleBehind.Plan.Done(emptySet(), emptySet(), emptySet())
        val start = SystemClock.uptimeMillis()
        var lastReorder: Long? = null
        var watching = moved
        val gone = LinkedHashSet<Int>()
        var done: SettleBehind.Plan.Done? = null
        while (done == null) {
            val now = SystemClock.uptimeMillis()
            when (val plan = SettleBehind.plan(watching, seenOnMain(watching), now - start, lastReorder?.let { now - it })) {
                is SettleBehind.Plan.Done -> done = plan.copy(gone = plan.gone + gone)
                is SettleBehind.Plan.Wait -> {
                    gone += plan.gone
                    watching = watching - plan.gone
                    if (plan.reorder.isNotEmpty()) {
                        lastReorder = now
                        sendToBack(plan.reorder)
                    }
                    Thread.sleep(SettleBehind.POLL_MS)
                }
            }
        }
        done
    } catch (t: Throwable) {
        Log.e(TAG, "settleBehind failed", t)
        null
    }

    private fun sendBackToClose(taskId: Int, displayId: Int) {
        if (!moveRoot(taskId, displayId)) removeTask(taskId)
    }

    private fun sortAndMove(displayId: Int, keep: Array<String>?, close: Array<String>?): Sorting {
        val closed = ArrayList<String>()
        val notes = LinkedHashSet<String>()
        val moved = ArrayList<AppsAfterTask.Fate>()
        val hidden = HashSet<Int>()
        try {
            val playing = playingUids()
            if (playing == null) notes += AppsAfterTask.NOTE_PLAYBACK_UNKNOWN
            val rows = rawTasksOn(displayId)
            val idField = TASK_INFO.getField("taskId")
            val byId = rows.associateBy { idField.getInt(it) }
            val fates = AppsAfterTask.decide(
                rows.map { afterTaskRow(it, playing) },
                AppsAfterTask.normalize(keep, myUser),
                AppsAfterTask.normalize(close, myUser),
            )
            var supported = true
            for (f in fates) {
                if (!f.keep) {
                    closed += AppsAfterTask.closedEntry(f)
                    removeTask(f.task.id)
                    continue
                }
                if (!supported) {
                    closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.MoveUnsupported))
                    removeTask(f.task.id)
                    continue
                }
                when (keepBehind(byId.getValue(f.task.id))) {
                    Behind.OK -> moved += f
                    Behind.HIDDEN -> { moved += f; hidden += f.task.id }
                    Behind.UNSUPPORTED -> {
                        supported = false
                        notes += AppsAfterTask.NOTE_MOVE_UNSUPPORTED
                        closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.MoveUnsupported))
                        removeTask(f.task.id)
                    }
                }
            }
            val playingNow = if (moved.isEmpty()) null else playingUids()
            val nowLoud = moved.map { f -> AppsAfterTask.recheck(f, rawTask(f.task.id)?.let { playingIn(it, playingNow) }) }
                .filter { !it.keep }
            for (f in nowLoud) {
                sendBackToClose(f.task.id, displayId)
                moved.removeAll { it.task.id == f.task.id }
                closed += AppsAfterTask.closedEntry(f)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "finishDisplay sortAndMove failed", t)
            notes += "error ${t.javaClass.simpleName}"
        }
        return Sorting(moved, closed, notes, hidden)
    }

    private fun closeOut(displayId: Int, sorting: Sorting, settled: SettleBehind.Plan.Done?): Bundle {
        val (moved, closed, notes) = Triple(sorting.moved, sorting.closed, sorting.notes)
        if (settled == null) notes += AppsAfterTask.NOTE_SETTLE_UNKNOWN
        else try {
            val ids = moved.mapTo(LinkedHashSet()) { it.task.id }
            val final = SettleBehind.closeOut(ids, settled.fallback, seenOnMain(ids))
            for (f in moved.filter { it.task.id in final.fallback }) {
                sendBackToClose(f.task.id, displayId)
                closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.StillInFront))
            }
            if (final.fallback.isNotEmpty()) notes += AppsAfterTask.NOTE_STILL_IN_FRONT
            moved.removeAll { it.task.id !in final.kept }
        } catch (t: Throwable) {
            Log.e(TAG, "finishDisplay closeOut failed", t)
            notes += "error ${t.javaClass.simpleName}"
        }
        val hidden = moved.count { it.task.id in sorting.hidden }
        if (hidden > 0) notes += "$hidden ${AppsAfterTask.NOTE_LEFT_HIDDEN}"
        val keptAt = SystemClock.elapsedRealtime()
        synchronized(kept) { moved.forEach { kept[it.task.id] = KeptTask(it.key, keptAt) } }
        // Close any leftover non-kept tasks still on display before releasing it.
        runCatching {
            val idField = TASK_INFO.getField("taskId")
            rawTasksOn(displayId).forEach { row -> removeTask(idField.getInt(row)) }
        }
        releaseDisplay(displayId)
        return Bundle().apply {
            putStringArray(AppsAfterTask.KEY_KEPT, moved.map { it.key }.toTypedArray())
            putStringArray(AppsAfterTask.KEY_CLOSED, closed.toTypedArray())
            putString(AppsAfterTask.KEY_NOTE, notes.joinToString("; ").ifEmpty { null })
        }
    }

    private fun finishDisplay(displayId: Int, keep: Array<String>?, close: Array<String>?): Bundle? {
        val sorting = synchronized(launchLock) {
            if (!ownDisplay(displayId)) return null
            sortAndMove(displayId, keep, close)
        }
        val settled = settleBehind(sorting.moved.mapTo(LinkedHashSet()) { it.task.id })
        return synchronized(launchLock) { closeOut(displayId, sorting, settled) }
    }

    private fun keptOnMain(packageName: String, userId: Int): List<Any> {
        if (synchronized(kept) { kept.isEmpty() }) return emptyList()
        val idField = TASK_INFO.getField("taskId")
        val displayField = TASK_INFO.getField("displayId")
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        val activeField = runCatching { TASK_INFO.getField("lastActiveTime") }.getOrNull()
        val all = rawAllTasks()
        val ids = synchronized(kept) {
            val alive = all.associateBy { idField.getInt(it) }
            kept.entries.removeAll { (id, k) ->
                val t = alive[id] ?: return@removeAll true
                k.userTookOver(runCatching { activeField?.getLong(t) }.getOrNull())
            }
            kept.keys.toSet()
        }
        return all.filter { t ->
            idField.getInt(t) in ids && displayField.getInt(t) == Display.DEFAULT_DISPLAY &&
                isCopy(t, packageName, userId) && visibleField?.getBoolean(t) != true
        }
    }

    private fun resumeKept(displayId: Int, packageName: String, userId: Int): Boolean {
        val row = runCatching { keptOnMain(packageName, userId).firstOrNull() }.getOrNull() ?: return false
        val id = TASK_INFO.getField("taskId").getInt(row)
        if (!moveRoot(id, displayId)) return false
        val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull()
        if (token != null) transact { wct -> wctCall(wct, "setHidden", token, false) }
        synchronized(kept) { kept.remove(id) }
        return true
    }

    private fun launchWithKeepResume(displayId: Int, argv: Array<String>): String {
        val isUriView = argv.contains("android.intent.action.VIEW") || argv.contains("-d")
        if (!isUriView) {
            val nIdx = argv.indexOf("-n")
            val compPkg = if (nIdx >= 0 && nIdx + 1 < argv.size) argv[nIdx + 1].substringBefore('/').takeIf { it.isNotBlank() } else null
            val pIdx = argv.indexOf("-p")
            val pkg = compPkg ?: if (pIdx >= 0 && pIdx + 1 < argv.size) argv[pIdx + 1].takeIf { it.isNotBlank() } else null
            if (pkg != null && synchronized(launchLock) { resumeKept(displayId, pkg, myUser) }) {
                return "Status: ok\nKeptResumed: $pkg\n"
            }
        }
        return runAmStart(argv)
    }

    private fun runCommand(argv: List<String>, timeoutSec: Long = 5): Pair<Int, String> = try {
        val process = ProcessBuilder(argv).redirectErrorStream(true).start()
        val text = StringBuilder()
        val pump = Thread {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { if (text.length < 32_768) text.appendLine(it) }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            process.destroy()
            pump.join(300)
            -1 to "timed out"
        } else {
            pump.join(500)
            process.exitValue() to text.toString()
        }
    } catch (t: Throwable) {
        -1 to (t.message ?: t.javaClass.simpleName)
    }

    /** Runs `am start …` as uid 2000; returns its combined output for diagnostics. */
    private fun runAmStart(argv: Array<String>): String {
        val (code, text) = runCommand(listOf("/system/bin/am") + argv.toList(), timeoutSec = 10)
        if (code == -1 && text == "timed out") {
            throw IllegalStateException("am start timed out")
        }
        return text
    }

    /** The root task that holds [taskId] (its own id when it is a root). */
    private fun rootIdOf(taskId: Int): Int? {
        val a = atmService()
        val list = runCatching { a.javaClass.getMethod("getAllRootTaskInfos").invoke(a) }
            .getOrElse { a.javaClass.getMethod("getAllStackInfos").invoke(a) } as List<*>
        for (o in list.filterNotNull()) {
            val own = (pub(o, "taskId") ?: pub(o, "stackId")) as? Int
            val kids = (pub(o, "childTaskIds") ?: pub(o, "taskIds")) as? IntArray
            if (own == taskId || kids?.contains(taskId) == true) return own
        }
        return null
    }

    private fun create(name: String, w: Int, h: Int, dpi: Int, requested: Int, surface: Surface): VirtualDisplay {
        val dm = displayManager()
        val baseTrust = TRUSTED or OWN_FOCUS or STEAL_TOP_FOCUS_DISABLED or PUBLIC or OWN_CONTENT_ONLY or
            SUPPORTS_TOUCH or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED
        val candidates = if (requested != 0) listOf(requested) else listOf(
            baseTrust or ROTATES_WITH_CONTENT,
            baseTrust,
        )
        var last: Throwable? = null
        for (f in candidates) {
            try {
                require(VScreenPolicy.supportsBackgroundFocus(f)) {
                    "Virtual display does not isolate focus from the main display"
                }
                val vd = dm.createVirtualDisplay(name, w, h, dpi, surface, f)
                    ?: throw IllegalStateException("createVirtualDisplay returned null")
                if (!applyImePolicyHide(vd.display.displayId)) {
                    Log.w(
                        TAG,
                        "Virtual display IME isolation unavailable: displayId=${vd.display.displayId}; " +
                            "keeping display without IME hide",
                    )
                }
                lastFlags = f
                return vd
            } catch (t: Throwable) { last = t }
        }
        throw last ?: IllegalStateException("no flags tried")
    }

    private fun setFullscreenWindowingMode(displayId: Int) {
        val ok = runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            wm.javaClass.getMethod("setWindowingMode", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(wm, displayId, 1)
            true
        }.getOrDefault(false)
        if (!ok) {
            runCommand(listOf("/system/bin/wm", "set-display-windowing-mode", "-d", "$displayId", "1"), timeoutSec = 3)
        }
    }

    private fun ensureOrientationWatch() {
        if (Build.VERSION.SDK_INT < 34 || synchronized(displays) { orientationWatch != null }) return
        val watch = runCatching {
            VScreenOrientationWatch(
                taskManager = atmService(),
                active = { synchronized(displays) { displays.isNotEmpty() } },
                onRequestedOrientation = { taskId, orientation -> requestedOrientations[taskId] = orientation },
                onTaskRemoved = { taskId -> requestedOrientations.remove(taskId) },
                sync = ::syncDisplayOrientations,
            )
        }.onFailure { Log.w(TAG, "display orientation watcher unavailable", it) }.getOrNull() ?: return
        val spare = synchronized(displays) {
            if (orientationWatch == null && displays.isNotEmpty()) {
                orientationWatch = watch
                null
            } else {
                watch
            }
        }
        spare?.close()
    }

    private fun syncDisplayOrientations() {
        val ours = synchronized(displays) { displays.toMap() }
        if (ours.isEmpty()) return
        val top = rawAllTasks().groupBy { TASK_INFO.getField("displayId").getInt(it) }
        for ((id, vd) in ours) runCatching {
            val task = top[id]?.firstOrNull() ?: return@runCatching
            val taskId = TASK_INFO.getField("taskId").getInt(task)
            val compat = runCatching { TASK_INFO.getField("appCompatTaskInfo").get(task) }.getOrNull() ?: task
            val cls = compat.javaClass
            if (runCatching { cls.getField("topActivityBoundsLetterboxed").getBoolean(compat) }.getOrDefault(true).not()) {
                return@runCatching
            }
            val width = runCatching { cls.getField("topActivityLetterboxWidth").getInt(compat) }.getOrDefault(0)
            val height = runCatching { cls.getField("topActivityLetterboxHeight").getInt(compat) }.getOrDefault(0)
            val display = vd.display
            val mode = display.mode
            val rotation = DisplayOrientation.rotation(
                mode.physicalWidth, mode.physicalHeight, display.rotation, width, height,
                requestedOrientations[taskId] ?: android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ) ?: return@runCatching
            if (!ownDisplay(id)) return@runCatching
            val ok = runCatching {
                val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
                val method = wm.javaClass.methods.first { it.name == "freezeDisplayRotation" }
                if (method.parameterTypes.size == 3) method.invoke(wm, id, rotation, "etax") else method.invoke(wm, id, rotation)
                true
            }.getOrDefault(false)
            if (!ok) {
                runCommand(listOf("/system/bin/wm", "user-rotation", "-d", "$id", "lock", "$rotation"), timeoutSec = 3)
            }
        }
    }

    private fun applyImePolicyHide(displayId: Int): Boolean = try {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val service = global.getMethod("getWindowManagerService").invoke(null) ?: return false
        val setPolicy = service.javaClass.methods.firstOrNull { it.name == "setDisplayImePolicy" && it.parameterCount == 2 }
            ?: return false
        val getPolicy = service.javaClass.methods.firstOrNull { it.name == "getDisplayImePolicy" && it.parameterCount == 1 }
            ?: return false
        if (getPolicy.invoke(service, displayId) == DISPLAY_IME_POLICY_HIDE) return true
        runCatching { setPolicy.invoke(service, displayId, DISPLAY_IME_POLICY_HIDE) }
        getPolicy.invoke(service, displayId) == DISPLAY_IME_POLICY_HIDE
    } catch (_: Exception) {
        false
    }

    private fun displayManager(): DisplayManager {
        val ctx = ShellContext(serviceContext())
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(ctx)
    }

    private fun systemContext(): Context {
        if (Looper.getMainLooper() == null) runCatching { Looper.prepareMainLooper() }
        val at = Class.forName("android.app.ActivityThread")
        val current = runCatching { at.getMethod("currentActivityThread").invoke(null) }.getOrNull()
            ?: at.getMethod("systemMain").invoke(null)
        return at.getMethod("getSystemContext").invoke(current) as Context
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PKG
        override fun getOpPackageName(): String = SHELL_PKG
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            if (Build.VERSION.SDK_INT >= 31) AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PKG).build()
            else super.getAttributionSource()
    }

    companion object {
        private const val TAG = "VScreenDisplayService"
        const val DESCRIPTOR = "io.github.icexxl.etax.channel.vscreen.VScreenDisplayService"
        const val CREATE = FIRST_CALL_TRANSACTION
        const val RELEASE = FIRST_CALL_TRANSACTION + 1
        const val PING = FIRST_CALL_TRANSACTION + 2
        const val INJECT_KEY = FIRST_CALL_TRANSACTION + 3
        const val INJECT_DRAG = FIRST_CALL_TRANSACTION + 4
        const val REMOVE_TASK = FIRST_CALL_TRANSACTION + 5
        const val LIST = FIRST_CALL_TRANSACTION + 6
        const val SET_SURFACE = FIRST_CALL_TRANSACTION + 7
        const val TOUCH = FIRST_CALL_TRANSACTION + 8
        const val ROTATION = FIRST_CALL_TRANSACTION + 9
        const val POINTER = FIRST_CALL_TRANSACTION + 10
        const val PARK = FIRST_CALL_TRANSACTION + 12
        const val MOVE_TASK = FIRST_CALL_TRANSACTION + 13
        const val LIST_TASKS = FIRST_CALL_TRANSACTION + 14
        const val FOCUSED = FIRST_CALL_TRANSACTION + 15
        const val FOCUS_TASK = FIRST_CALL_TRANSACTION + 16
        const val DISPLAY_OF_TASK = FIRST_CALL_TRANSACTION + 17
        const val LAUNCH = FIRST_CALL_TRANSACTION + 18
        const val SET_AUDIO_MUTED = FIRST_CALL_TRANSACTION + 19
        const val RESTORE_ALL_AUDIO = FIRST_CALL_TRANSACTION + 20
        const val IS_VISIBLE_ON_MAIN = FIRST_CALL_TRANSACTION + 21
        const val WATCH_MAIN_SCREEN = FIRST_CALL_TRANSACTION + 22
        const val MAIN_ARRIVALS = FIRST_CALL_TRANSACTION + 23
        const val FINISH_DISPLAY = FIRST_CALL_TRANSACTION + 24
        const val INJECT_TIMED_STROKE = FIRST_CALL_TRANSACTION + 25
        const val LAST_START = FIRST_CALL_TRANSACTION + 26

        const val FINGER_MAX_IDLE_MS = 30_000L
        const val ORPHAN_MS = 20 * 60_000L
        /** Bump when protocol changes so Stellar restarts old daemons. */
        const val PROTOCOL = 11
        const val DESTROY_CODE = 16777115
        private const val SHELL_PKG = "com.android.shell"

        private const val STROKE_MAX_POINTS = 1_024
        private const val STROKE_MAX_MS = 10_000L
        private const val INJECT_MODE_ASYNC = 0
        private const val INJECT_MODE_WAIT_FOR_RESULT = 1
        private const val INJECT_MODE_WAIT_FOR_FINISH = 2
        private const val PER_USER_RANGE = 100_000
        private const val MAX_TASKS = 100
        private const val ACTIVITY_TYPE_UNDEFINED = 0
        private const val ACTIVITY_TYPE_STANDARD = 1

        private val PACKAGE_RE = Regex("""[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+""")
        private val TASK_INFO: Class<*> by lazy { Class.forName("android.app.TaskInfo") }
        private val WCT: Class<*> by lazy { Class.forName("android.window.WindowContainerTransaction") }

        private const val PUBLIC = 1 shl 0
        private const val OWN_CONTENT_ONLY = 1 shl 3
        private const val SUPPORTS_TOUCH = 1 shl 6
        private const val HOST_APPLICATION_ID = "io.github.icexxl.etax"
        private const val DISPLAY_IME_POLICY_HIDE = 2
        private const val ROTATES_WITH_CONTENT = 1 shl 7
        private const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val TRUSTED = 1 shl 10
        private const val OWN_DISPLAY_GROUP = 1 shl 11
        private const val ALWAYS_UNLOCKED = 1 shl 12
        private const val TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val OWN_FOCUS = 1 shl 14
        private const val DEVICE_DISPLAY_GROUP = 1 shl 15
        private const val STEAL_TOP_FOCUS_DISABLED = 1 shl 16

        fun defaultFlagLadder(): List<Int> {
            val basic = PUBLIC or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or ROTATES_WITH_CONTENT or DESTROY_CONTENT_ON_REMOVAL
            val out = ArrayList<Int>()
            if (Build.VERSION.SDK_INT >= 34) {
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED or OWN_FOCUS or DEVICE_DISPLAY_GROUP or STEAL_TOP_FOCUS_DISABLED
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED or OWN_FOCUS or DEVICE_DISPLAY_GROUP
            }
            if (Build.VERSION.SDK_INT >= 33) {
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED
                out += basic or TRUSTED
            }
            out += basic
            out += PUBLIC or OWN_CONTENT_ONLY
            return out
        }

        fun isTrusted(flags: Int) = flags and TRUSTED != 0
        fun keepsMainFocus(flags: Int) = flags and STEAL_TOP_FOCUS_DISABLED != 0

        fun flagNames(flags: Int): List<String> = listOf(
            PUBLIC to "PUBLIC", OWN_CONTENT_ONLY to "OWN_CONTENT_ONLY", SUPPORTS_TOUCH to "SUPPORTS_TOUCH",
            ROTATES_WITH_CONTENT to "ROTATES_WITH_CONTENT", DESTROY_CONTENT_ON_REMOVAL to "DESTROY_CONTENT_ON_REMOVAL",
            TRUSTED to "TRUSTED", OWN_DISPLAY_GROUP to "OWN_DISPLAY_GROUP", ALWAYS_UNLOCKED to "ALWAYS_UNLOCKED",
            TOUCH_FEEDBACK_DISABLED to "TOUCH_FEEDBACK_DISABLED", OWN_FOCUS to "OWN_FOCUS",
            DEVICE_DISPLAY_GROUP to "DEVICE_DISPLAY_GROUP", STEAL_TOP_FOCUS_DISABLED to "STEAL_TOP_FOCUS_DISABLED",
        ).filter { flags and it.first != 0 }.map { it.second }
    }
}
