package ir.faipco.portal

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** خطای پاسخ سرور؛ code=401 یعنی توکن دستگاه باطل شده است. */
class ApiException(val code: Int, message: String) : IOException(message)

/**
 * ارتباط با API پرتال (/api/v1/mobile/...). فقط از رشته‌ی پس‌زمینه صدا زده می‌شود.
 * احراز هویت دستگاه با هدر X-Device-Token است، نه رمز کاربر.
 */
object Api {
    private val base = BuildConfig.PORTAL_URL + "/api/v1/mobile"

    private fun request(
        method: String, path: String, token: String?, body: JSONObject?, allowEmptyResponse: Boolean = true,
    ): JSONObject {
        val conn = (URL(base + path).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = 15000
            readTimeout = if (path.endsWith("?wait=true")) 60000 else 20000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "FaipcoAndroid/${BuildConfig.VERSION_NAME}")
            if (token != null) setRequestProperty("X-Device-Token", token)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                throw ApiException(code, if (detail.isNullOrBlank()) "خطای سرور ($code)" else detail)
            }
            if (text.isBlank()) {
                if (!allowEmptyResponse) throw IOException("پاسخ تنظیمات اپ خالی است.")
                return JSONObject()
            }
            if (text.trim() == "null") return JSONObject() // Legacy /app/latest with no uploaded APK.
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Public pre-login bootstrap through the existing release endpoint. Current servers
     * return a release or JSON null and use bundled permission defaults. Only a future
     * additive permission_policy field changes them; this does not create admin controls.
     * null means unknown/network or malformed response, so saved state must be preserved.
     */
    fun featureSettings(): FeatureSettings? = try {
        val response = request("GET", "/app/latest?policy=true", null, null, allowEmptyResponse = false)
        FeatureSettings(enabled = true, permissionPolicy = PermissionPolicy.fromLatestResponse(response))
    } catch (e: ApiException) {
        if (e.code == 404) FeatureSettings(enabled = false) else null
    } catch (e: IOException) {
        null
    } catch (e: org.json.JSONException) {
        null
    }

    /** Compatibility only; normal callers use Work.refreshFeatureSettings to apply the full snapshot. */
    fun featureEnabled(): Boolean? = featureSettings()?.enabled

    fun register(code: String, info: JSONObject): JSONObject = request("POST", "/devices/register", null, info.put("code", code))

    fun status(token: String, status: JSONObject): JSONObject = request("POST", "/device/status", token, status)

    fun widget(token: String) = request("GET", "/widget/summary", token, null)

    fun inbox(token: String, wait: Boolean) =
        request("GET", "/device/notifications?wait=$wait", token, null).getJSONArray("items")

    fun confirm(token: String, id: Long, action: String) =
        request("POST", "/device/notifications/$id/$action", token, JSONObject())

    fun geofences(token: String): JSONObject = request("GET", "/device/geofences", token, null)

    /** ورود/خروج؛ ctx برای کرنومتر لحظه‌ی ارسال (زمان رویدادها را سرور با آن و ساعت خودش حساب می‌کند). */
    fun events(ctx: android.content.Context, token: String, events: JSONArray): JSONObject =
        request("POST", "/device/events", token, Clock.stampBatch(ctx, JSONObject().put("events", events)))

    /** خطاهای بخش بومی اپ برای «گزارش خطاها». */
    fun errors(token: String, errors: JSONArray): JSONObject =
        request("POST", "/device/errors", token, JSONObject().put("errors", errors))

    /** «آنلاین در محیط کار»: گزارش‌های online / alive. */
    fun workWindows(token: String): JSONObject = request("POST", "/device/work-windows", token, null, false)

    fun connectivity(ctx: android.content.Context, token: String, events: JSONArray): JSONObject =
        request("POST", "/device/connectivity", token, Clock.stampBatch(ctx, JSONObject().put("intervals", events)))
}
