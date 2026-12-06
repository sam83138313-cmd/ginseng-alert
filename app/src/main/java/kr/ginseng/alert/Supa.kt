package kr.ginseng.alert

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Supabase REST(PostgREST) 를 직접 호출. 공유 요청 → 관리자 승인 → 모든 사용자에게 배포. */
object Supa {
    // 대시보드 주소를 넣었거나 끝에 /rest/v1 이 붙어 있어도 동작하게 정리
    private val url = BuildConfig.SUPABASE_URL.trim().trimEnd('/').removeSuffix("/rest/v1").let {
        Regex("supabase\\.com/dashboard/project/([a-z0-9]+)").find(it)?.let { m -> "https://${m.groupValues[1]}.supabase.co" } ?: it
    }
    val host get() = url
    var lastError = ""
    private val key = BuildConfig.SUPABASE_KEY
    val enabled get() = url.isNotBlank() && key.isNotBlank()

    private fun req(method: String, path: String, body: String? = null): String {
        val con = URL(url + path).openConnection() as HttpURLConnection
        con.requestMethod = method
        con.connectTimeout = 8000
        con.readTimeout = 8000
        con.setRequestProperty("apikey", key)
        // 예전 anon 키(eyJ...)는 JWT 라 Authorization 에도 넣고, 새 publishable 키(sb_...)는 apikey 만 보냄
        if (key.startsWith("eyJ")) con.setRequestProperty("Authorization", "Bearer $key")
        if (body != null) {
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json")
            con.setRequestProperty("Prefer", "return=representation")
            con.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = con.responseCode
        val stream = if (code < 400) con.inputStream else con.errorStream
        val txt = stream?.bufferedReader()?.use { it.readText() } ?: ""
        con.disconnect()
        if (code >= 400) { lastError = "HTTP $code ${txt.take(160)}"; throw IOException(lastError) }
        return txt
    }

    /** 공유 요청을 보내고 서버 id 를 돌려줌. */
    fun submit(c: Context, item: JSONObject): String {
        val b = JSONObject()
            .put("device_id", Store.deviceId(c))
            .put("crop", item.getString("crop"))
            .put("memo", item.optString("memo"))
            .put("lat", item.getDouble("lat"))
            .put("lon", item.getDouble("lon"))
            .put("radius", item.optInt("radius", 30))
        val r = JSONArray(req("POST", "/rest/v1/submissions", b.toString()))
        return r.getJSONObject(0).getString("id")
    }

    /** 승인된 공유 등록을 받아 캐시하고, 내가 보낸 요청의 상태를 갱신. */
    fun syncAll(c: Context): Boolean {
        if (!enabled) return false
        return try {
            val approved = req("GET", "/rest/v1/submissions?status=eq.approved&select=id,crop,memo,lat,lon,radius")
            Store.prefs(c).edit().putString("shared_cache", JSONArray(approved).toString()).apply()
            val dev = URLEncoder.encode(Store.deviceId(c), "UTF-8")
            val mine = JSONArray(req("GET", "/rest/v1/submissions?device_id=eq.$dev&select=id,status"))
            val st = HashMap<String, String>()
            for (i in 0 until mine.length()) st[mine.getJSONObject(i).getString("id")] = mine.getJSONObject(i).getString("status")
            synchronized(Store) {
                val a = Store.myItems(c)
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    st[o.optString("remoteId")]?.let { o.put("status", it) }
                }
                Store.saveMyItems(c, a)
            }
            true
        } catch (e: Exception) {
            lastError = e.message ?: e.toString()
            false
        }
    }
}
