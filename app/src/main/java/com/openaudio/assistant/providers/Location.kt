package com.openaudio.assistant.providers

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import com.openaudio.assistant.core.AppLog as Log
import androidx.core.content.ContextCompat
import com.openaudio.assistant.core.Config
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 定位 Provider：GPS/网络定位（街道级，优先）+ IP 定位（城市级，兜底）。
 *
 * 链路：
 *  - GPS：LocationManager 三源取坐标（缓存优先，否则单次请求 12s 超时）
 *         → 系统 Geocoder 逆地理编码转城市名（零 Key，走 ColorOS 内置位置服务）
 *         → 失败时坐标仍写入缓存（LLM 可用），城市名沿用 IP 定位结果
 *  - IP：ip-api.com（HTTP 免 Key，已在 network_security_config.xml 放行明文）
 *
 * 新鲜度策略（手机场景）：
 *  - lastKnownLocation 仅 30 分钟内可用；GPS 坐标超过 30 分钟后每次打开 App 静默重定位
 *  - 城市名缓存 24h（GPS 重定位成功时即时刷新）
 */
object LocationProvider {

    private const val TAG = "LocationProvider"
    private const val TTL_MS = 24 * 60 * 60 * 1000L
    // 主源：太平洋国内库（按运营商实际数据判定，对电信/联通/移动地址段更准；GBK 由 OkHttp 按响应头自动解码）
    private const val PCONLINE_ENDPOINT =
        "https://whois.pconline.com.cn/ipJson.jsp?json=true"
    // 兜底：ip-api.com 国外库（按地址段 WHOIS 注册地判定，部分国内段会误判省市）
    private const val IP_ENDPOINT =
        "http://ip-api.com/json/?lang=zh-CN&fields=status,city,regionName"
    /** lastKnownLocation 与 GPS 坐标的新鲜窗口：手机可能随时换地方，仅 30 分钟内可信 */
    private const val COORD_FRESH_MS = 30 * 60 * 1000L

    // ---------------- 读取 ----------------

    /** 生效城市：手动覆盖（最高优先级，不过期）→ 有效缓存城市（TTL 内）→ null（不发起网络请求） */
    fun cachedCity(): String? {
        val manual = Config.s(Config.K_LOCATION_MANUAL).trim()
        if (manual.isNotBlank()) return manual
        val ts = Config.s(Config.K_LOCATION_TS).toLongOrNull() ?: return null
        if (System.currentTimeMillis() - ts > TTL_MS) return null
        return Config.s(Config.K_LOCATION_CITY).takeIf { it.isNotBlank() }
    }

    /** 是否已授予定位权限（FINE 或 COARSE 任一） */
    fun hasLocationPermission(ctx: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }

    // ---------------- GPS 链路 ----------------

    /**
     * GPS 定位：拿坐标 → Geocoder 转城市名。
     * @return 城市名；坐标有效但无城市名时返回 null（坐标已缓存，城市沿用 IP）
     */
    @SuppressLint("MissingPermission")
    suspend fun refreshGps(ctx: Context): String? {
        if (!hasLocationPermission(ctx)) {
            Log.i(TAG, "GPS 跳过：未授予定位权限")
            return null
        }
        val coord = fetchCoordinate(ctx)
        if (coord == null) {
            Log.i(TAG, "GPS 未取到坐标")
            return null
        }
        val (lat, lon) = coord
        Config.putS(Config.K_LOCATION_LAT, lat.toString())
        Config.putS(Config.K_LOCATION_LON, lon.toString())
        Config.putS(Config.K_LOCATION_TS, System.currentTimeMillis().toString())
        Config.putS(Config.K_LOCATION_COORD_TS, System.currentTimeMillis().toString())

        val city = geocodeCity(ctx, lat, lon)
        return if (city.isNullOrBlank()) {
            Config.putS(Config.K_LOCATION_SRC, "gps-coord")
            Log.i(TAG, "GPS 坐标已缓存 ($lat, $lon)，Geocoder 无结果（城市沿用 IP 定位）")
            null
        } else {
            Config.putS(Config.K_LOCATION_CITY, city)
            Config.putS(Config.K_LOCATION_SRC, "gps")
            Log.i(TAG, "GPS 定位成功: ($lat, $lon) city=$city")
            city
        }
    }

    /** GPS 后台预取（打开 App 时调用）：坐标 30 分钟内成功过则跳过；无权限静默跳过 */
    fun prefetchGpsAsync(ctx: Context) {
        if (!hasLocationPermission(ctx)) return
        // 坐标新鲜度看独立时间戳（城市缓存时间戳会被 IP 定位刷新，不能混用）
        val coordTs = Config.s(Config.K_LOCATION_COORD_TS).toLongOrNull()
        val gpsFresh = coordTs != null &&
                System.currentTimeMillis() - coordTs < COORD_FRESH_MS &&
                Config.s(Config.K_LOCATION_LAT).isNotBlank()
        if (gpsFresh) return
        Thread {
            try {
                runBlocking { refreshGps(ctx) }
            } catch (e: Exception) {
                Log.w(TAG, "GPS 预取失败: ${e.message}")
            }
        }.apply {
            name = "location-gps-prefetch"
            isDaemon = true
        }.start()
    }

    /** 取坐标：三源最近已知位置（30 分钟内且精度可信）→ 否则单次请求（NETWORK+GPS 先到先用，12 秒超时） */
    @SuppressLint("MissingPermission")
    private suspend fun fetchCoordinate(ctx: Context): DoubleArray? {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null

        // 1) 各 provider 的最近已知位置，取 30 分钟内最新（更旧的位置对手机不可信）
        val cached = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ).filter { runCatching { lm.allProviders.contains(it) }.getOrDefault(false) }
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < COORD_FRESH_MS }
            .filter { !it.hasAccuracy() || it.accuracy < 2000f }   // 误差>2km 的旧定位丢弃
            .maxByOrNull { it.time }
        if (cached != null) {
            Log.i(TAG, "使用缓存位置: (${cached.latitude}, ${cached.longitude})")
            return doubleArrayOf(cached.latitude, cached.longitude)
        }

        // 2) 单次请求：NETWORK（室内快）+ GPS（室外准）并行，先到先用
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            Log.i(TAG, "无可用定位 provider")
            return null
        }
        return try {
            withTimeoutOrNull(12_000) {   // NETWORK 通常秒级先回；GPS 室内冷启动拖太久就放弃本轮，避免长等待
                suspendCancellableCoroutine<Location?> { cont ->
                    lateinit var listener: LocationListener
                    listener = LocationListener { loc ->
                        runCatching { lm.removeUpdates(listener) }
                        if (cont.isActive) cont.resume(loc)
                    }
                    providers.forEach { p ->
                        lm.requestLocationUpdates(p, 0L, 0f, listener, Looper.getMainLooper())
                    }
                    cont.invokeOnCancellation {
                        runCatching { lm.removeUpdates(listener) }
                    }
                }
            }?.let { doubleArrayOf(it.latitude, it.longitude) }
        } catch (e: Exception) {
            Log.w(TAG, "GPS 单次请求失败: ${e.message}")
            null
        }
    }

    /** 系统 Geocoder 逆地理编码（零 Key）：locality > subAdminArea > adminArea */
    private fun geocodeCity(ctx: Context, lat: Double, lon: Double): String? {
        return try {
            if (!Geocoder.isPresent()) {
                Log.i(TAG, "设备无 Geocoder 服务")
                return null
            }
            @Suppress("DEPRECATION")
            val addrs = Geocoder(ctx, Locale.CHINA).getFromLocation(lat, lon, 1) ?: return null
            val a = addrs.firstOrNull() ?: return null
            a.locality ?: a.subAdminArea ?: a.adminArea
        } catch (e: Exception) {
            Log.w(TAG, "Geocoder 逆地理失败: ${e.message}")
            null
        }
    }

    // ---------------- IP 定位（双源：国内库为主，国外库兜底） ----------------

    /**
     * IP 定位刷新（网络请求）：先查太平洋国内库（准确），失败再退回 ip-api.com。
     * 任一成功即写入缓存并返回城市名；全部失败返回 null。
     */
    suspend fun refresh(): String? {
        // 手动覆盖生效时完全跳过网络定位
        if (Config.s(Config.K_LOCATION_MANUAL).trim().isNotBlank()) return cachedCity()
        return try {
            refreshByPconline() ?: refreshByIpApi()
        } catch (e: Exception) {
            Log.w(TAG, "IP 定位失败: ${e.message}")
            null
        }
    }

    /**
     * 太平洋国内库（whois.pconline.com.cn）：
     * 响应 Content-Type 为 GBK，OkHttp body.string() 按响应头自动解码；
     * 返回示例 {"ip":"1.2.3.4","pro":"广东省","proCode":"440000","city":"广州市","cityCode":"440100","err":""}
     */
    private suspend fun refreshByPconline(): String? {
        return try {
            val text = Http.get(PCONLINE_ENDPOINT, emptyMap())
            val json = JSONObject(text)
            if (json.optString("err").isNotBlank()) {
                Log.w(TAG, "pconline 返回 err: ${text.take(120)}")
                return null
            }
            val city = json.optString("city", "")
            val region = json.optString("pro", "")
            if (city.isBlank()) {
                Log.w(TAG, "pconline city 为空: ${text.take(120)}")
                return null
            }
            Config.putS(Config.K_LOCATION_CITY, city)
            Config.putS(Config.K_LOCATION_REGION, region)
            Config.putS(Config.K_LOCATION_TS, System.currentTimeMillis().toString())
            Config.putS(Config.K_LOCATION_SRC, "ip-pconline")
            Log.i(TAG, "IP 定位成功(pconline): region=$region city=$city")
            city
        } catch (e: Exception) {
            Log.w(TAG, "pconline 定位失败，回退 ip-api: ${e.message}")
            null
        }
    }

    /** ip-api.com 国外库兜底（旧数据源；对部分国内地址段会按注册地误判省市） */
    private suspend fun refreshByIpApi(): String? {
        return try {
            val text = Http.get(IP_ENDPOINT, emptyMap())
            val json = JSONObject(text)
            if (json.optString("status") != "success") {
                Log.w(TAG, "IP 定位接口返回非 success: ${text.take(120)}")
                return null
            }
            val city = json.optString("city", "")
            val region = json.optString("regionName", "")
            if (city.isBlank()) return null
            Config.putS(Config.K_LOCATION_CITY, city)
            Config.putS(Config.K_LOCATION_REGION, region)
            Config.putS(Config.K_LOCATION_TS, System.currentTimeMillis().toString())
            Config.putS(Config.K_LOCATION_SRC, "ip-api")
            Log.i(TAG, "IP 定位成功(ip-api 兜底): region=$region city=$city")
            city
        } catch (e: Exception) {
            Log.w(TAG, "ip-api 兜底也失败: ${e.message}")
            null
        }
    }

    /** 服务启动时后台预取 IP 定位：缓存有效则跳过，过期/无缓存则刷新（城市名兜底） */
    fun prefetchAsync() {
        Thread {
            try {
                runBlocking {
                    if (cachedCity() == null) refresh()
                }
            } catch (_: Exception) {
                // 预取失败不影响主流程
            }
        }.apply {
            name = "location-prefetch"
            isDaemon = true
        }.start()
    }
}
