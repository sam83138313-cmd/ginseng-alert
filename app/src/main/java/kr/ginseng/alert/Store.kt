package kr.ginseng.alert

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 알림 대상 하나. ring 이 있으면 필지 폴리곤, 없으면 (lat,lon) 중심 반경 radius 원. */
data class Hazard(
    val id: String,
    val type: String,          // ginseng | greenhouse | user | shared
    val title: String,
    val detail: String,
    val lat: Double,
    val lon: Double,
    val ring: List<DoubleArray>?,   // [lon, lat]
    val radius: Double,
    val prob: Double?
)

object Geo {
    private const val MX = 111320.0
    private const val MY = 110540.0

    fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val k = cos(Math.toRadians(lat1))
        return hypot((lon2 - lon1) * k * MX, (lat2 - lat1) * MY)
    }

    /** 현재 위치에서 대상까지의 거리(m). 필지 안이면 0. */
    fun dist(lat0: Double, lon0: Double, h: Hazard): Double {
        val ring = h.ring ?: return max(0.0, meters(lat0, lon0, h.lat, h.lon) - h.radius)
        // 대충 먼 필지는 중심 거리로 빠르게 거름
        val rough = meters(lat0, lon0, h.lat, h.lon)
        if (rough > 2000) return rough
        val k = cos(Math.toRadians(lat0))
        var inside = false
        var best = Double.MAX_VALUE
        val n = ring.size
        var j = n - 1
        for (i in 0 until n) {
            val xi = (ring[i][0] - lon0) * k * MX
            val yi = (ring[i][1] - lat0) * MY
            val xj = (ring[j][0] - lon0) * k * MX
            val yj = (ring[j][1] - lat0) * MY
            if ((yi > 0) != (yj > 0) && 0.0 < xi + (0.0 - yi) * (xj - xi) / (yj - yi)) inside = !inside
            best = min(best, segDist(xi, yi, xj, yj))
            j = i
        }
        return if (inside) 0.0 else best
    }

    private fun segDist(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val l = dx * dx + dy * dy
        var t = if (l == 0.0) 0.0 else (-ax * dx - ay * dy) / l
        t = t.coerceIn(0.0, 1.0)
        return hypot(ax + t * dx, ay + t * dy)
    }

    fun bearing(lat0: Double, lon0: Double, lat: Double, lon: Double): Double {
        val b = Math.toDegrees(atan2((lon - lon0) * cos(Math.toRadians(lat0)), lat - lat0))
        return (b + 360.0) % 360.0
    }

    fun dir8(b: Double): String =
        arrayOf("북", "북동", "동", "남동", "남", "남서", "서", "북서")[((b + 22.5) / 45.0).toInt() % 8]
}

object Store {
    private var base: List<Hazard>? = null
    private var route: List<DoubleArray>? = null

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun typeName(t: String) = when (t) {
        "ginseng" -> "인삼밭"
        "greenhouse" -> "비닐하우스"
        "shared" -> "공유 등록"
        else -> "내 등록"
    }

    fun color(t: String): Int = when (t) {
        "ginseng" -> 0xFFE8B04A.toInt()
        "greenhouse" -> 0xFF3B9AE1.toInt()
        else -> 0xFFA77BEA.toInt()
    }

    @Synchronized
    fun base(c: Context): List<Hazard> {
        base?.let { return it }
        val txt = c.assets.open("hazards.json").bufferedReader().use { it.readText() }
        val arr = JSONArray(txt)
        val out = ArrayList<Hazard>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val ra = o.getJSONArray("ring")
            val ring = (0 until ra.length()).map {
                val p = ra.getJSONArray(it); doubleArrayOf(p.getDouble(0), p.getDouble(1))
            }
            val type = o.getString("type")
            val prob = if (o.isNull("prob")) null else o.getDouble("prob")
            val title = if (type == "ginseng") "인삼밭 · AI ${((prob ?: 0.0) * 100).roundToInt()}%" else "비닐하우스"
            val detail = o.getString("addr").replace("강원특별자치도 ", "") + " · " + o.getInt("area") + "㎡"
            out.add(Hazard(o.getString("id"), type, title, detail, o.getDouble("lat"), o.getDouble("lon"), ring, 0.0, prob))
        }
        base = out
        return out
    }

    fun center(c: Context): DoubleArray {
        val b = base(c)
        return doubleArrayOf(b.map { it.lat }.average(), b.map { it.lon }.average())
    }

    // ---------- 내 등록 ----------
    fun myItems(c: Context): JSONArray = JSONArray(prefs(c).getString("my_items", "[]"))

    fun saveMyItems(c: Context, a: JSONArray) = prefs(c).edit().putString("my_items", a.toString()).apply()

    @Synchronized
    fun updateMyItem(c: Context, id: String, f: (JSONObject) -> Unit) {
        val a = myItems(c)
        for (i in 0 until a.length()) if (a.getJSONObject(i).getString("id") == id) f(a.getJSONObject(i))
        saveMyItems(c, a)
    }

    @Synchronized
    fun removeMyItem(c: Context, id: String) {
        val a = myItems(c)
        val b = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).getString("id") != id) b.put(a.getJSONObject(i))
        saveMyItems(c, b)
    }

    fun statusLabel(s: String) = when (s) {
        "pending" -> "승인 대기 (내 화면에는 적용 중)"
        "approved" -> "승인됨 · 모든 사용자에게 적용"
        "rejected" -> "반려됨 · 내 화면에만 적용"
        else -> "내 화면에만 적용"
    }

    fun deviceId(c: Context): String {
        val p = prefs(c)
        p.getString("device_id", null)?.let { return it }
        val id = UUID.randomUUID().toString()
        p.edit().putString("device_id", id).apply()
        return id
    }

    fun radius(c: Context) = prefs(c).getInt("radius", 100)

    fun all(c: Context): List<Hazard> {
        val p = prefs(c)
        val out = ArrayList<Hazard>()
        val showG = p.getBoolean("show_ginseng", true)
        val showH = p.getBoolean("show_greenhouse", true)
        val showU = p.getBoolean("show_user", true)
        for (h in base(c)) if ((h.type == "ginseng" && showG) || (h.type == "greenhouse" && showH)) out.add(h)
        if (!showU) return out
        val mine = myItems(c)
        val myRemote = HashSet<String>()
        for (i in 0 until mine.length()) {
            val o = mine.getJSONObject(i)
            myRemote.add(o.optString("remoteId"))
            val memo = o.optString("memo")
            out.add(
                Hazard(
                    "my_" + o.getString("id"), "user", "내 등록 · " + o.getString("crop"),
                    if (memo.isBlank()) statusLabel(o.optString("status")) else memo,
                    o.getDouble("lat"), o.getDouble("lon"), null, o.optDouble("radius", 30.0), null
                )
            )
        }
        val shared = JSONArray(p.getString("shared_cache", "[]"))
        for (i in 0 until shared.length()) {
            val o = shared.getJSONObject(i)
            if (o.optString("id") in myRemote) continue
            val memo = o.optString("memo")
            out.add(
                Hazard(
                    "sh_" + o.getString("id"), "shared", "공유 · " + o.optString("crop"),
                    if (memo.isBlank() || memo == "null") "관리자 승인 등록" else memo,
                    o.getDouble("lat"), o.getDouble("lon"), null, o.optDouble("radius", 30.0), null
                )
            )
        }
        return out
    }

    /** 시연용 자동 경로: 인삼밭·비닐하우스 몇 곳을 잇는 순환 경로를 10m 간격 점으로. */
    @Synchronized
    fun route(c: Context): List<DoubleArray> {
        route?.let { return it }
        val b = base(c)
        val g = b.filter { it.type == "ginseng" }
        val h = b.filter { it.type == "greenhouse" }
        val pick = ArrayList<Hazard>()
        g.forEachIndexed { i, x -> if (i % 14 == 0) pick.add(x) }
        h.forEachIndexed { i, x -> if (i % 45 == 0) pick.add(x) }
        if (pick.isEmpty()) return emptyList()
        // 가장 가까운 곳부터 차례로 방문
        val order = ArrayList<Hazard>()
        val left = ArrayList(pick)
        var cur = left.removeAt(0)
        order.add(cur)
        while (left.isNotEmpty()) {
            val nx = left.minBy { Geo.meters(cur.lat, cur.lon, it.lat, it.lon) }
            left.remove(nx); order.add(nx); cur = nx
        }
        order.add(order[0])
        val pts = ArrayList<DoubleArray>()
        for (i in 0 until order.size - 1) {
            val a = order[i]
            val z = order[i + 1]
            val d = Geo.meters(a.lat, a.lon, z.lat, z.lon)
            val steps = max(1, (d / 10.0).toInt())
            for (s in 0 until steps) {
                val t = s.toDouble() / steps
                pts.add(doubleArrayOf(a.lat + (z.lat - a.lat) * t, a.lon + (z.lon - a.lon) * t))
            }
        }
        route = pts
        return pts
    }

    /** 현재 위치 기준 반경 안 대상 (가까운 순). */
    fun near(c: Context, lat: Double, lon: Double): List<Pair<Hazard, Double>> {
        val r = radius(c).toDouble()
        return all(c).asSequence()
            .filter { abs(it.lat - lat) < 0.02 && abs(it.lon - lon) < 0.03 }
            .map { it to Geo.dist(lat, lon, it) }
            .filter { it.second <= r }
            .sortedBy { it.second }
            .toList()
    }
}
