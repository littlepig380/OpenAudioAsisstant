package com.openaudio.assistant

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import com.openaudio.assistant.core.Config

/**
 * 通用设置：定位城市覆盖等杂项。
 * 城市覆盖写透定位缓存（优先级最高），回答天气/本地生活问题时立即以该城市为准。
 */
class GeneralSettingsActivity : BaseSettingsActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_general)
        setupTopBar(getString(R.string.general_title))

        bindText(R.id.etManualCity, Config.K_LOCATION_MANUAL)

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            // 定位城市覆盖：非空则写透到定位缓存（region 清空，避免与旧缓存省份矛盾）；
            // 清空则清掉缓存城市，服务重启预取时立即用新数据源（pconline 国内库）重新定位
            val manualCity = findViewById<EditText>(R.id.etManualCity).text.toString().trim()
            Config.putS(Config.K_LOCATION_MANUAL, manualCity)
            if (manualCity.isNotBlank()) {
                Config.putS(Config.K_LOCATION_CITY, manualCity)
                Config.putS(Config.K_LOCATION_REGION, "")
                Config.putS(Config.K_LOCATION_TS, System.currentTimeMillis().toString())
                Config.putS(Config.K_LOCATION_SRC, "manual")
            } else {
                Config.putS(Config.K_LOCATION_CITY, "")
                Config.putS(Config.K_LOCATION_REGION, "")
            }
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
