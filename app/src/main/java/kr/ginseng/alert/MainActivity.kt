package kr.ginseng.alert

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/** 브이월드 위성 타일 (WMTS: /{z}/{y}/{x}) */
class VWorldSat(private val key: String) : OnlineTileSourceBase(
    "VWorldSat", 6, 19, 256, ".jpeg", arrayOf("https://api.vworld.kr/req/wmts/1.0.0/")
) {
    override fun getTileURLString(i: Long): String =
        baseUrl + key + "/Satellite/" + MapTileIndex.getZoom(i) + "/" + MapTileIndex.getY(i) + "/" + MapTileIndex.getX(i) + ".jpeg"
}

class MainActivity : Activity() {

    private lateinit var map: MapView
    private lateinit var status: TextView
    private lateinit var btnRun: TextView
    private val h = Handler(Looper.getMainLooper())
    private val hazardOverlays = ArrayList<Overlay>()
    private var meMarker: Marker? = null
    private var meCircle: Polygon? = null
    private var pendingStart = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private val prefs get() = Store.prefs(this)
    private val mode get() = prefs.getString("mode", "real") ?: "real"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().apply {
            load(this@MainActivity, getSharedPreferences("osm", MODE_PRIVATE))
            userAgentValue = packageName
            osmdroidBasePath = filesDir
            osmdroidTileCache = File(cacheDir, "tiles")
            additionalHttpRequestProperties["Referer"] = "http://localhost"
        }
        window.statusBarColor = 0xFF13261E.toInt()

        val root = FrameLayout(this)
        map = MapView(this).apply {
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            if (BuildConfig.VWORLD_KEY.isNotBlank()) setTileSource(VWorldSat(BuildConfig.VWORLD_KEY))
            else setTileSource(TileSourceFactory.MAPNIK)
            maxZoomLevel = 19.0
            minZoomLevel = 7.0
            isTilesScaledToDpi = true
        }
        val c = Store.center(this)
        map.controller.setZoom(16.0)
        map.controller.setCenter(GeoPoint(c[0], c[1]))
        root.addView(map, FrameLayout.LayoutParams(-1, -1))

        // 상단 상태 카드
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = round(0xF213261E.toInt(), 16)
            elevation = dp(4).toFloat()
        }
        top.addView(TextView(this).apply {
            text = "인삼밭 알림"
            textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFE8B04A.toInt())
        })
        status = TextView(this).apply { textSize = 13f; setTextColor(Color.WHITE); setPadding(0, dp(2), 0, dp(6)) }
        top.addView(status)
        top.addView(TextView(this).apply { textSize = 12f; text = legend() })
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(12), dp(12), dp(12), 0) })

        // 하단 버튼
        val hint = TextView(this).apply {
            text = "지도를 길게 누르면 주의할 작물을 등록할 수 있어요"
            textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = round(0x9913261E.toInt(), 12)
        }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(96) })

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = round(0xF213261E.toInt(), 18)
            elevation = dp(4).toFloat()
        }
        btnRun = barBtn("알림 시작", true) { if (OverlayService.running) stopAlert() else startFlow() }
        bar.addView(btnRun, LinearLayout.LayoutParams(0, -2, 1.4f).apply { marginEnd = dp(6) })
        bar.addView(barBtn("시연", false) { demoDialog() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        bar.addView(barBtn("내 등록", false) { myDialog() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        bar.addView(barBtn("설정", false) { settingsDialog() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(24)) })

        setContentView(root)

        map.overlays.add(0, MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                if (mode == "sim") { setSim(p); return true }
                return false
            }
            override fun longPressHelper(p: GeoPoint): Boolean { registerDialog(p); return true }
        }))
        drawHazards()
        h.post(poll)
        if (!prefs.getBoolean("intro_seen", false)) intro()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        if (pendingStart && Settings.canDrawOverlays(this)) { pendingStart = false; startFlow() }
        refreshRemote()
    }

    override fun onPause() { super.onPause(); map.onPause() }

    override fun onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy() }

    // ---------- UI 도우미 ----------
    private fun round(color: Int, r: Int) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(color) }

    private fun barBtn(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(12), 0, dp(12))
        setTextColor(if (primary) 0xFF13261E.toInt() else Color.WHITE)
        background = round(if (primary) 0xFFE8B04A.toInt() else 0x26FFFFFF, 12)
        setOnClickListener { onClick() }
    }

    private fun legend(): CharSequence {
        val sb = SpannableStringBuilder()
        fun add(dot: Int, t: String) {
            val s = sb.length
            sb.append("● ")
            sb.setSpan(ForegroundColorSpan(dot), s, s + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(t).append("   ")
            sb.setSpan(ForegroundColorSpan(0xFFB8C7BE.toInt()), s + 2, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        add(Store.color("ginseng"), "인삼밭(AI)")
        add(Store.color("greenhouse"), "비닐하우스")
        add(Store.color("user"), "사용자 등록")
        return sb
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------- 지도 그리기 ----------
    private fun drawHazards() {
        map.overlays.removeAll(hazardOverlays.toSet())
        hazardOverlays.clear()
        for (hz in Store.all(this)) {
            val col = Store.color(hz.type)
            val pg = Polygon(map)
            val ring = hz.ring
            pg.setPoints(if (ring != null) ring.map { GeoPoint(it[1], it[0]) }
            else Polygon.pointsAsCircle(GeoPoint(hz.lat, hz.lon), hz.radius))
            pg.fillPaint.color = (col and 0x00FFFFFF) or (if (hz.type == "ginseng") 0x66000000 else 0x55000000)
            pg.outlinePaint.color = col
            pg.outlinePaint.strokeWidth = dp(2).toFloat()
            pg.setOnClickListener { _, _, pos ->
                if (mode == "sim") setSim(pos)
                else infoDialog(hz)
                true
            }
            hazardOverlays.add(pg)
        }
        map.overlays.addAll(hazardOverlays)
        // 내 위치는 맨 위
        meCircle?.let { map.overlays.remove(it); map.overlays.add(it) }
        meMarker?.let { map.overlays.remove(it); map.overlays.add(it) }
        map.invalidate()
    }

    private fun infoDialog(hz: Hazard) {
        val p = currentPos()
        val extra = if (p != null) {
            val d = Geo.dist(p[0], p[1], hz)
            "\n\n현재 위치에서 ${Geo.dir8(Geo.bearing(p[0], p[1], hz.lat, hz.lon))} ${d.roundToInt()}m"
        } else ""
        val why = when (hz.type) {
            "ginseng" -> "\n\n항공사진을 AI(ResNet18)가 판별했어요. 공공 지도에는 인삼밭 구분이 없어요."
            "greenhouse" -> "\n\n팜맵 '시설' 분류(비닐하우스 등 시설재배지)예요."
            "shared" -> "\n\n다른 방제사가 등록하고 관리자가 승인한 정보예요."
            else -> ""
        }
        AlertDialog.Builder(this).setTitle(hz.title).setMessage(hz.detail + extra + why)
            .setPositiveButton("확인", null).show()
    }

    private fun currentPos(): DoubleArray? {
        val la = prefs.getString("cur_lat", null)?.toDoubleOrNull()
        val lo = prefs.getString("cur_lon", null)?.toDoubleOrNull()
        val show = OverlayService.running || mode == "sim"
        return if (la != null && lo != null && show) doubleArrayOf(la, lo) else null
    }

    private val poll = object : Runnable {
        override fun run() {
            try { tickUi() } catch (_: Exception) {}
            h.postDelayed(this, 1000)
        }
    }

    private fun tickUi() {
        val on = OverlayService.running
        btnRun.text = if (on) "알림 중지" else "알림 시작"
        val modeText = when (mode) { "sim" -> "시연: 지도 탭 위치"; "route" -> "시연: 자동 경로"; else -> "실제 GPS" }
        val pos = currentPos()
        val r = Store.radius(this)
        var line = if (on) "작동 중 · 반경 ${r}m · $modeText" else "꺼짐 · 반경 ${r}m · $modeText"
        if (pos != null) {
            val near = Store.near(this, pos[0], pos[1])
            line += if (near.isEmpty()) "\n주변 주의 필지 없음" else "\n주의 ${near.size}곳 · 가장 가까운 곳: ${near[0].first.title} ${near[0].second.roundToInt()}m"
            val gp = GeoPoint(pos[0], pos[1])
            val mk = meMarker ?: Marker(map).also { m ->
                m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                m.icon = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(0xFF2F80ED.toInt()); setStroke(dp(3), Color.WHITE); setSize(dp(20), dp(20))
                }
                m.setOnMarkerClickListener { _, _ -> true }
                meMarker = m
            }
            val cc = meCircle ?: Polygon(map).also { pg ->
                pg.fillPaint.color = 0x222F80ED
                pg.outlinePaint.color = 0xCC2F80ED.toInt()
                pg.outlinePaint.strokeWidth = dp(2).toFloat()
                pg.setOnClickListener { _, _, p -> if (mode == "sim") setSim(p); true }
                meCircle = pg
            }
            mk.position = gp
            cc.setPoints(Polygon.pointsAsCircle(gp, r.toDouble()))
            if (!map.overlays.contains(cc)) map.overlays.add(cc)
            if (!map.overlays.contains(mk)) map.overlays.add(mk)
            if (mode == "route") map.controller.animateTo(gp)
            map.invalidate()
        } else {
            meMarker?.let { map.overlays.remove(it) }
            meCircle?.let { map.overlays.remove(it) }
        }
        status.text = line
    }

    // ---------- 알림 켜기 (권한 순서대로) ----------
    private fun startFlow() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("asked_notif", false)
        ) {
            prefs.edit().putBoolean("asked_notif", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("다른 앱 위에 표시")
                .setMessage("방제 앱을 쓰는 동안에도 오른쪽 위에 작은 알림 원을 띄우려면 '다른 앱 위에 표시' 권한이 필요해요.\n\n다음 화면에서 '인삼밭 알림'을 허용한 뒤 뒤로 돌아와 주세요.")
                .setPositiveButton("허용하러 가기") { _, _ ->
                    pendingStart = true
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("취소", null).show()
            return
        }
        startForegroundService(Intent(this, OverlayService::class.java))
        toast("알림을 켰어요. 이제 방제 앱을 열어도 오른쪽 위 원으로 알려드려요.")
    }

    private fun stopAlert() {
        stopService(Intent(this, OverlayService::class.java))
        toast("알림을 껐어요.")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && (grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED)) {
            toast("위치 권한이 있어야 주변 인삼밭을 알려드릴 수 있어요.")
            return
        }
        startFlow()
    }

    private fun refreshRemote() {
        if (!Supa.enabled) return
        Thread { if (Supa.syncAll(this)) runOnUiThread { drawHazards() } }.start()
    }

    // ---------- 시연 ----------
    private fun setSim(p: GeoPoint) {
        prefs.edit().putString("mode", "sim")
            .putString("sim_lat", p.latitude.toString()).putString("sim_lon", p.longitude.toString())
            .putString("cur_lat", p.latitude.toString()).putString("cur_lon", p.longitude.toString()).apply()
        tickUi()
    }

    private fun demoDialog() {
        val items = arrayOf("실제 GPS 위치 사용", "지도를 탭한 곳을 내 위치로", "자동 경로 재생 (인삼밭·하우스 순회)")
        val cur = when (mode) { "sim" -> 1; "route" -> 2; else -> 0 }
        AlertDialog.Builder(this).setTitle("시연 모드")
            .setSingleChoiceItems(items, cur) { d, which ->
                when (which) {
                    0 -> { prefs.edit().putString("mode", "real").apply(); toast("실제 GPS 위치로 알려드려요.") }
                    1 -> {
                        val c = map.mapCenter
                        setSim(GeoPoint(c.latitude, c.longitude))
                        toast("지도를 탭하면 그 위치로 이동해요.")
                    }
                    2 -> {
                        prefs.edit().putString("mode", "route").apply()
                        val r = Store.route(this)
                        if (r.isNotEmpty()) map.controller.animateTo(GeoPoint(r[0][0], r[0][1]))
                        toast(if (OverlayService.running) "경로를 따라 이동해요. 다른 앱을 열어도 알림이 떠요." else "'알림 시작'을 누르면 경로를 따라 이동해요.")
                    }
                }
                d.dismiss()
                tickUi()
            }
            .setNegativeButton("닫기", null).show()
    }

    // ---------- 사용자 등록 ----------
    private fun field(hint: String, value: String = "", number: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setText(value)
        if (number) inputType = InputType.TYPE_CLASS_NUMBER
    }

    private fun registerDialog(p: GeoPoint) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val crop = field("작물·정보 (예: 양봉장, 유기농 배추)")
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (s in listOf("양봉장", "친환경", "과수원", "축사")) {
            chips.addView(TextView(this).apply {
                text = s; textSize = 13f; setTextColor(0xFF13261E.toInt())
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = round(0x22A77BEA, 14)
                setOnClickListener { crop.setText(s) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        val memo = field("메모 (선택)")
        val rad = field("주의 반경(m)", "30", number = true)
        val share = CheckBox(this).apply {
            text = if (Supa.enabled) "다른 방제사에게도 공유 요청\n(관리자 승인 후 모든 사용자에게 적용)" else "공유 요청 (서버 미연결)"
            isEnabled = Supa.enabled
            isChecked = false
        }
        val info = TextView(this).apply {
            text = "체크하지 않으면 내 화면에만 바로 적용돼요."
            textSize = 12f; setTextColor(0xFF6B7A72.toInt())
        }
        box.addView(crop); box.addView(chips); box.addView(memo); box.addView(rad); box.addView(share); box.addView(info)
        AlertDialog.Builder(this).setTitle("주의 작물 등록").setView(box)
            .setPositiveButton("등록") { _, _ ->
                val name = crop.text.toString().trim()
                if (name.isEmpty()) { toast("작물·정보를 입력해 주세요."); return@setPositiveButton }
                val item = JSONObject()
                    .put("id", UUID.randomUUID().toString())
                    .put("crop", name)
                    .put("memo", memo.text.toString().trim())
                    .put("lat", p.latitude).put("lon", p.longitude)
                    .put("radius", rad.text.toString().toIntOrNull()?.coerceIn(5, 500) ?: 30)
                    .put("status", if (share.isChecked) "pending" else "local")
                    .put("remoteId", "")
                val a = Store.myItems(this); a.put(item); Store.saveMyItems(this, a)
                drawHazards()
                if (!share.isChecked) { toast("내 화면에 등록했어요."); return@setPositiveButton }
                val id = item.getString("id")
                Thread {
                    try {
                        val rid = Supa.submit(this, item)
                        Store.updateMyItem(this, id) { it.put("remoteId", rid) }
                        runOnUiThread { toast("내 화면에 등록하고 공유 요청을 보냈어요. 관리자 승인 후 모든 사용자에게 보여요.") }
                    } catch (e: Exception) {
                        Store.updateMyItem(this, id) { it.put("status", "local") }
                        val why = (e.message ?: e.toString()).take(200)
                        runOnUiThread {
                            AlertDialog.Builder(this).setTitle("공유 요청 실패")
                                .setMessage("내 화면에는 저장했어요.\n\n서버: ${Supa.host}\n오류: $why")
                                .setPositiveButton("확인", null).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton("취소", null).show()
    }

    private fun myDialog() {
        val a = Store.myItems(this)
        if (a.length() == 0) {
            AlertDialog.Builder(this).setTitle("내 등록")
                .setMessage("아직 등록한 작물이 없어요.\n지도를 길게 누르면 등록할 수 있어요.")
                .setPositiveButton("확인", null).show()
            return
        }
        val labels = (0 until a.length()).map {
            val o = a.getJSONObject(it)
            "${o.getString("crop")} · 반경 ${o.optInt("radius", 30)}m\n${Store.statusLabel(o.optString("status"))}"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("내 등록 (${a.length()})")
            .setItems(labels) { _, i ->
                val o = a.getJSONObject(i)
                AlertDialog.Builder(this).setTitle(o.getString("crop"))
                    .setMessage(Store.statusLabel(o.optString("status")) + if (o.optString("memo").isNotBlank()) "\n\n" + o.optString("memo") else "")
                    .setPositiveButton("지도에서 보기") { _, _ ->
                        map.controller.animateTo(GeoPoint(o.getDouble("lat"), o.getDouble("lon")))
                        map.controller.setZoom(18.0)
                    }
                    .setNegativeButton("삭제") { _, _ ->
                        Store.removeMyItem(this, o.getString("id")); drawHazards(); toast("삭제했어요.")
                    }
                    .setNeutralButton("닫기", null).show()
            }
            .setNegativeButton("닫기", null).show()
        refreshRemote()
    }

    // ---------- 설정 ----------
    private fun settingsDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(12), 0, dp(4)) }
        box.addView(label("알림 반경"))
        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val opts = listOf(50, 100, 200, 300)
        for (r in opts) rg.addView(RadioButton(this).apply { text = "${r}m"; id = View.generateViewId(); tag = r; isChecked = r == Store.radius(this@MainActivity) })
        box.addView(rg)
        box.addView(label("표시할 대상"))
        fun cb(t: String, key: String, def: Boolean = true) = CheckBox(this).apply { text = t; isChecked = prefs.getBoolean(key, def) }
        val g = cb("인삼밭 (AI 판별)", "show_ginseng")
        val gh = cb("비닐하우스 (팜맵 시설)", "show_greenhouse")
        val u = cb("사용자 등록 (내 등록 + 승인된 공유)", "show_user")
        val snd = cb("알림 소리", "sound")
        box.addView(g); box.addView(gh); box.addView(u)
        box.addView(label("알림")); box.addView(snd)
        box.addView(TextView(this).apply {
            textSize = 12f; setTextColor(0xFF6B7A72.toInt()); setPadding(0, dp(12), 0, 0)
            text = "AI 모델: ResNet18 전이학습 · 테스트 정확도 97.7% · 인삼밭 재현율 100%\n" +
                "데이터: 팜맵(필지·시설 분류) · 브이월드(항공사진)\n" +
                "시연 지역: 홍천군 영귀미면 일대 · 인삼밭 115곳 · 비닐하우스 187곳\n" +
                "공유 서버: " + (if (Supa.enabled) Supa.host else "미연결") + " · 버전 " + BuildConfig.VERSION_NAME +
                (if (Supa.lastError.isNotBlank()) "\n최근 오류: " + Supa.lastError else "")
        })
        val sv = ScrollView(this); sv.addView(box)
        AlertDialog.Builder(this).setTitle("설정").setView(sv)
            .setPositiveButton("저장") { _, _ ->
                val sel = rg.findViewById<RadioButton>(rg.checkedRadioButtonId)?.tag as? Int ?: 100
                prefs.edit().putInt("radius", sel)
                    .putBoolean("show_ginseng", g.isChecked).putBoolean("show_greenhouse", gh.isChecked)
                    .putBoolean("show_user", u.isChecked).putBoolean("sound", snd.isChecked).apply()
                drawHazards(); tickUi()
            }
            .setNegativeButton("취소", null).show()
    }

    private fun intro() {
        AlertDialog.Builder(this).setTitle("인삼밭 알림")
            .setMessage(
                "드론 방제 중 주변의 인삼밭·비닐하우스를 알려드려요.\n\n" +
                    "1. '알림 시작'을 누르고 권한을 허용해요.\n" +
                    "2. 평소 쓰는 방제 앱을 열어요.\n" +
                    "3. 주의 필지가 반경 안에 들어오면 오른쪽 위 원이 색으로 바뀌고 진동이 울려요. 원을 누르면 자세히 볼 수 있어요.\n\n" +
                    "현장이 아닐 때는 '시연'에서 자동 경로를 재생해 보세요."
            )
            .setPositiveButton("시작하기") { _, _ -> prefs.edit().putBoolean("intro_seen", true).apply() }
            .show()
    }

}
