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
import android.util.Log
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
 *  - GPS：LocationManager 三源取坐标（缓存优先，否则单次请求 15s 超时）
 *         → 系统 Geocoder 逆地理编码转城市名（零 Key，走 ColorOS 内置位置服务）
 *         → 失败时坐标仍写入缓存（LLM 可用），城市名沿用 IP 定位结果
 *  - IP：ip-api.com（HTTP 免 Key，已在 network_security_config.xml 放行明文）
 *
 * 结果统一缓存于 SharedPreferences（城市 24h TTL），服务/App 启动时后台预取，不阻塞主流程。
 */
object LocationProvider {

    private const val TAG = "LocationProvider"
    private const val TTL_MS = 24 * 60 * 60 * 1000L
    private const val IP_ENDPOINT =
        "http://ip-api.com/json/?lang=zh-CN&fields=status,city,regionName"
    private const val LOC_STALE_MS = 24 * 60 * 60 * 1000L   // 缓存位置 24h 内可用（家用台机位置不变，宽容复用）

    // ---------------- 读取 ----------------

    /** 有效缓存的城市（TTL 内）；无缓存或过期返回 null（不发起网络请求） */
    fun cachedCity(): String? {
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

    /** GPS 后台预取（打开 App 时调用）：24h 内 GPS 成功过则跳过；无权限静默跳过 */
    fun prefetchGpsAsync(ctx: Context) {
        if (!hasLocationPermission(ctx)) return
        val ts = Config.s(Config.K_LOCATION_TS).toLongOrNull()
        val gpsFresh = ts != null &&
                System.currentTimeMillis() - ts < TTL_MS &&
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

    /** 取坐标：三源缓存位置（30 分钟内）→ 否则单次请求（NETWORK+GPS 先到先用，15 秒超时） */
    @SuppressLint("MissingPermission")
    private suspend fun fetchCoordinate(ctx: Context): DoubleArray? {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null

        // 1) 各 provider 的最近已知位置，取 30 分钟内最新的
        val cached = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ).filter { runCatching { lm.allProviders.contains(it) }.getOrDefault(false) }
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < LOC_STALE_MS }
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
            withTimeoutOrNull(45_000) {   // 室内 GPS 冷启动慢 + 老机型网络定位响应慢，耐心等待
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

    // ---------------- IP 兜底 ----------------

    /**
     * IP 定位刷新（网络请求）。成功写入缓存并返回城市名；失败返回 null。
     */
    suspend fun refresh(): String? {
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
            Config.putS(Config.K_LOCATION_SRC, "ip")
            Log.i(TAG, "IP 定位成功: region=$region city=$city")
            city
        } catch (e: Exception) {
            Log.w(TAG, "IP 定位失败: ${e.message}")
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
