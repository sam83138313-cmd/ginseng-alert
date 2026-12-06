package kr.ginseng.alert

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 백그라운드에서 위치를 보고, 반경 안에 인삼밭·비닐하우스·등록 작물이 들어오면
 * 다른 앱(방제 앱) 위 오른쪽 위에 작은 원으로 알려주는 서비스.
 */
class OverlayService : Service(), LocationListener {

    companion object {
        @Volatile var running = false
        const val ACTION_STOP = "kr.ginseng.alert.STOP"
        private const val CH = "alert"
        private const val NID = 1
    }

    private lateinit var wm: WindowManager
    private var lm: LocationManager? = null
    private var bubble: TextView? = null
    private var bp: WindowManager.LayoutParams? = null
    private var panel: LinearLayout? = null
    private var pp: WindowManager.LayoutParams? = null
    private var panelOpen = false
    private val h = Handler(Looper.getMainLooper())
    private var realLat = Double.NaN
    private var realLon = Double.NaN
    private var routeIdx = 0
    private var prevIds = setOf<String>()
    private var current: List<Pair<Hazard, Double>> = emptyList()
    private var curLat = Double.NaN
    private var curLon = Double.NaN
    private var lastSync = 0L
    private var lastNote = ""
    private var tone: ToneGenerator? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "주의 필지 알림", NotificationManager.IMPORTANCE_LOW))
        val n = note("알림 작동 중", "주변 주의 필지를 확인하고 있어요")
        if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(NID, n)
        try { tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90) } catch (_: Exception) {}
        if (Settings.canDrawOverlays(this)) addBubble()
        startLocation()
        h.post(tick)
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        try { lm?.removeUpdates(this) } catch (_: Exception) {}
        try { bubble?.let { wm.removeView(it) } } catch (_: Exception) {}
        try { if (panelOpen) panel?.let { wm.removeView(it) } } catch (_: Exception) {}
        tone?.release()
        super.onDestroy()
    }

    // ---------------- 위치 ----------------
    @SuppressLint("MissingPermission")
    private fun startLocation() {
        val m = getSystemService(LOCATION_SERVICE) as LocationManager
        lm = m
        try {
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (m.isProviderEnabled(p)) {
                    m.requestLocationUpdates(p, 2000L, 0f, this, Looper.getMainLooper())
                    m.getLastKnownLocation(p)?.let { onLocationChanged(it) }
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    override fun onLocationChanged(l: Location) {
        realLat = l.latitude
        realLon = l.longitude
    }

    @Deprecated("old api")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    // ---------------- 1초마다 판단 ----------------
    private val tick = object : Runnable {
        override fun run() {
            try { update() } catch (_: Exception) {}
            h.postDelayed(this, 1000)
        }
    }

    private fun update() {
        val p = Store.prefs(this)
        var lat = realLat
        var lon = realLon
        when (p.getString("mode", "real")) {
            "route" -> {
                val r = Store.route(this)
                if (r.isNotEmpty()) {
                    routeIdx = (routeIdx + 1) % r.size
                    lat = r[routeIdx][0]; lon = r[routeIdx][1]
                }
            }
            "sim" -> {
                lat = p.getString("sim_lat", null)?.toDoubleOrNull() ?: Double.NaN
                lon = p.getString("sim_lon", null)?.toDoubleOrNull() ?: Double.NaN
            }
        }
        if (bubble == null && Settings.canDrawOverlays(this)) addBubble()
        if (lat.isNaN() || lon.isNaN()) {
            current = emptyList()
            renderBubble(searching = true)
            return
        }
        curLat = lat; curLon = lon
        p.edit().putString("cur_lat", lat.toString()).putString("cur_lon", lon.toString()).apply()

        current = Store.near(this, lat, lon)
        val ids = current.map { it.first.id }.toSet()
        val fresh = ids - prevIds
        if (fresh.isNotEmpty()) feedback()
        prevIds = ids
        renderBubble(searching = false)
        if (panelOpen) renderPanel()

        val text = if (current.isEmpty()) "반경 ${Store.radius(this)}m 안 주의 필지 없음"
        else {
            val (hz, d) = current[0]
            "${Store.typeName(hz.type)} ${Geo.dir8(Geo.bearing(lat, lon, hz.lat, hz.lon))} ${distText(d)} 외 ${current.size - 1}곳"
        }
        if (text != lastNote) {
            lastNote = text
            getSystemService(NotificationManager::class.java).notify(NID, note(if (current.isEmpty()) "알림 작동 중" else "주의 ${current.size}곳", text))
        }

        val now = System.currentTimeMillis()
        if (Supa.enabled && now - lastSync > 5 * 60 * 1000) {
            lastSync = now
            Thread { Supa.syncAll(this) }.start()
        }
    }

    private fun distText(d: Double) = if (d < 1) "필지 안" else "${d.roundToInt()}m"

    private fun feedback() {
        val p = Store.prefs(this)
        try {
            @Suppress("DEPRECATION")
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            else getSystemService(VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 90, 180), -1))
        } catch (_: Exception) {}
        if (p.getBoolean("sound", true)) try { tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 250) } catch (_: Exception) {}
        bubble?.animate()?.scaleX(1.35f)?.scaleY(1.35f)?.setDuration(160)?.withEndAction {
            bubble?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(160)
        }
    }

    private fun note(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("인삼밭 알림 · $title")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null as Icon?, "알림 끄기", stop).build())
            .build()
    }

    // ---------------- 오른쪽 위 작은 원 ----------------
    private fun overlayParams(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.END }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val b = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            elevation = dp(6).toFloat()
        }
        val params = overlayParams(dp(58), dp(58)).apply { x = dp(10); y = dp(110) }
        var sx = 0f; var sy = 0f; var ix = 0; var iy = 0; var moved = false
        b.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ix = params.x; iy = params.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        params.x = ix - dx.roundToInt(); params.y = iy + dy.roundToInt()
                        wm.updateViewLayout(v, params)
                        placePanel()
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) togglePanel()
            }
            true
        }
        try {
            wm.addView(b, params)
            bubble = b; bp = params
            renderBubble(searching = true)
        } catch (_: Exception) {}
    }

    private fun renderBubble(searching: Boolean) {
        val b = bubble ?: return
        val bg = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(3), 0xFFFFFFFF.toInt()) }
        if (searching || current.isEmpty()) {
            bg.setColor(0xCC2E4A3E.toInt())
            b.text = if (searching) "…" else "✓"
            b.setTextColor(0xFFFFFFFF.toInt())
            b.alpha = 0.75f
        } else {
            val t = current[0].first.type
            bg.setColor(Store.color(t))
            b.text = current.size.toString()
            b.setTextColor(if (t == "ginseng") 0xFF13261E.toInt() else 0xFFFFFFFF.toInt())
            b.alpha = 1f
        }
        b.background = bg
    }

    private fun togglePanel() {
        if (panelOpen) {
            try { panel?.let { wm.removeView(it) } } catch (_: Exception) {}
            panelOpen = false
            return
        }
        val pn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xF213261E.toInt()) }
            elevation = dp(8).toFloat()
        }
        panel = pn
        pp = overlayParams(dp(290), WindowManager.LayoutParams.WRAP_CONTENT)
        placePanel(add = true)
        renderPanel()
    }

    private fun placePanel(add: Boolean = false) {
        val p = pp ?: return
        val b = bp ?: return
        p.x = b.x
        p.y = b.y + dp(64)
        val v = panel ?: return
        try {
            if (add) { wm.addView(v, p); panelOpen = true }
            else if (panelOpen) wm.updateViewLayout(v, p)
        } catch (_: Exception) {}
    }

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun renderPanel() {
        val pn = panel ?: return
        pn.removeAllViews()
        val r = Store.radius(this)
        pn.addView(tv(if (current.isEmpty()) "반경 ${r}m 안 주의 필지 없음" else "반경 ${r}m 안 주의 ${current.size}곳", 15f, 0xFFFFFFFF.toInt(), true))
        if (current.isEmpty()) {
            pn.addView(tv("방제를 계속해도 괜찮아요.", 13f, 0xFFB8C7BE.toInt()).apply { setPadding(0, dp(4), 0, 0) })
        }
        for ((hz, d) in current.take(5)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            val dot = View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Store.color(hz.type)) }
            }
            row.addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(10) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val dir = if (d < 1) "" else Geo.dir8(Geo.bearing(curLat, curLon, hz.lat, hz.lon)) + " "
            col.addView(tv("${hz.title}  ·  $dir${distText(d)}", 14f, 0xFFFFFFFF.toInt(), true))
            col.addView(tv(hz.detail, 12f, 0xFFB8C7BE.toInt()).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            pn.addView(row)
        }
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        fun btn(label: String, fill: Int, fg: Int, onClick: () -> Unit) = tv(label, 14f, fg, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(9), 0, dp(9))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(fill) }
            setOnClickListener { onClick() }
        }
        btns.addView(btn("지도에서 보기", 0xFFE8B04A.toInt(), 0xFF13261E.toInt()) {
            togglePanel()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        btns.addView(btn("접기", 0x33FFFFFF, 0xFFFFFFFF.toInt()) { togglePanel() },
            LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT))
        pn.addView(btns)
    }
}
