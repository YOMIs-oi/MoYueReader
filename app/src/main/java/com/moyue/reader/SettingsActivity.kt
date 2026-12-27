package com.moyue.reader

import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.moyue.reader.ai.DeepSeekClient
import com.moyue.reader.data.ReaderSettings
import com.moyue.reader.data.Store
import com.moyue.reader.databinding.ActivitySettingsBinding
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.statusBarColor = ContextCompat.getColor(this, R.color.paper)
        window.navigationBarColor = ContextCompat.getColor(this, R.color.paper)
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, binding.root).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.aboutVersion.text = "当前版本：v${BuildConfig.VERSION_NAME}"
        val models = arrayOf("deepseek-chat", "deepseek-reasoner")
        binding.modelSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            models
        )
        val prefs = Store.prefs()
        binding.apiKeyInput.setText(prefs.getString("deepseek_key", ""))
        val model = prefs.getString("deepseek_model", "deepseek-chat")
        binding.modelSpinner.setSelection(models.indexOf(model).coerceAtLeast(0))

        binding.saveButton.setOnClickListener { saveAndFinish() }
        binding.testButton.setOnClickListener { testConnection() }
        binding.restoreButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setMessage("恢复默认的字号、行距、页边距与配色？")
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.restore_defaults) { _, _ ->
                    val old = Store.settings()
                    val fresh = ReaderSettings()
                    old.fontSize = fresh.fontSize
                    old.lineHeight = fresh.lineHeight
                    old.letterSpacing = fresh.letterSpacing
                    old.imageScale = fresh.imageScale
                    old.marginH = fresh.marginH
                    old.marginV = fresh.marginV
                    old.fontFamily = fresh.fontFamily
                    old.textColor = fresh.textColor
                    old.backgroundColor = fresh.backgroundColor
                    old.themeId = fresh.themeId
                    old.justify = fresh.justify
                    old.textIndent = fresh.textIndent
                    old.paragraphSpacing = fresh.paragraphSpacing
                    old.readingMode = fresh.readingMode
                    old.scrollChapterNav = fresh.scrollChapterNav
                    old.edgeBrightnessGesture = fresh.edgeBrightnessGesture
                    old.pinchFontSizeGesture = fresh.pinchFontSizeGesture
                    old.nativeTxtEngine = fresh.nativeTxtEngine
                    old.hideSystemBars = fresh.hideSystemBars
                    old.brightness = fresh.brightness
                    old.pageAnimation = fresh.pageAnimation
                    old.keepScreenOn = fresh.keepScreenOn
                    old.tapActions = fresh.tapActions
                    old.tapZoneEnabled = fresh.tapZoneEnabled
                    old.swipePageTurn = fresh.swipePageTurn
                    old.volumeKeyPageTurn = fresh.volumeKeyPageTurn
                    old.showFooterInfo = fresh.showFooterInfo
                    old.pdfNightInvert = fresh.pdfNightInvert
                    old.pdfAutoCrop = fresh.pdfAutoCrop
                    old.customFontPath = fresh.customFontPath
                    old.customFontName = fresh.customFontName
                    Store.saveSettings()
                    Toast.makeText(this, R.string.restored, Toast.LENGTH_SHORT).show()
                }
                .show()
        }
    }

    private fun saveAndFinish() {
        val key = binding.apiKeyInput.text.toString().trim()
        val model = binding.modelSpinner.selectedItem?.toString() ?: "deepseek-chat"
        Store.prefs().edit()
            .putString("deepseek_key", key)
            .putString("deepseek_model", model)
            .apply()
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun testConnection() {
        val key = binding.apiKeyInput.text.toString().trim()
        val model = binding.modelSpinner.selectedItem?.toString() ?: "deepseek-chat"
        Store.prefs().edit()
            .putString("deepseek_key", key)
            .putString("deepseek_model", model)
            .apply()
        if (key.isBlank()) {
            binding.testStatus.text = "请先填写 API Key"
            return
        }
        binding.testButton.isEnabled = false
        binding.testStatus.text = "正在连接…"
        lifecycleScope.launch {
            runCatching { DeepSeekClient.testKey(this@SettingsActivity) }
                .onSuccess {
                    binding.testStatus.text = getString(R.string.deepseek_ok)
                }
                .onFailure { e ->
                    binding.testStatus.text = getString(R.string.deepseek_fail, e.message ?: "未知错误")
                }
            binding.testButton.isEnabled = true
        }
    }
}
