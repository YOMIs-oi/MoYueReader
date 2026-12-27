package com.moyue.reader.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.moyue.reader.R
import com.moyue.reader.data.ReaderSettings
import com.moyue.reader.data.ReaderThemes
import com.moyue.reader.databinding.SheetAppearanceBinding
import com.moyue.reader.util.Fmt
import kotlin.math.roundToInt

class AppearanceSheet(
    private val activity: AppCompatActivity,
    private val settings: ReaderSettings,
    private val isPdf: Boolean = false,
    private val onLive: () -> Unit,
    private val onHideBarsChanged: () -> Unit,
    private val onSave: () -> Unit
) {
    private val binding = SheetAppearanceBinding.inflate(LayoutInflater.from(activity))
    private val dialog = BottomSheetDialog(activity)
    private var selectedBg = settings.backgroundColor
    private var selectedText = settings.textColor

    init {
        dialog.setContentView(binding.root)
        binding.appearanceClose.setOnClickListener { dialog.dismiss() }
        binding.brightnessSeek.progress = if (settings.brightness >= 0f) {
            (settings.brightness * 100).roundToInt().coerceIn(5, 100)
        } else 50
        binding.brightnessSeek.setOnSeekBarChangeListener(simpleSeek {
            settings.brightness = it / 100f
            updateBrightnessLabel()
            onLive()
        })
        binding.followSystemBrightness.setOnClickListener {
            settings.brightness = -1f
            updateBrightnessLabel()
            onLive()
        }
        binding.hideBarsSwitch.isChecked = settings.hideSystemBars
        binding.hideBarsSwitch.setOnCheckedChangeListener { _, checked ->
            settings.hideSystemBars = checked
            onHideBarsChanged()
        }
        binding.animationSwitch.isChecked = settings.pageAnimation
        binding.animationSwitch.setOnCheckedChangeListener { _, checked ->
            settings.pageAnimation = checked
            onLive()
        }
        binding.keepScreenSwitch.isChecked = settings.keepScreenOn
        binding.keepScreenSwitch.setOnCheckedChangeListener { _, checked ->
            settings.keepScreenOn = checked
            onLive()
        }
        binding.footerInfoSwitch.isChecked = settings.showFooterInfo
        binding.footerInfoSwitch.setOnCheckedChangeListener { _, checked ->
            settings.showFooterInfo = checked
            onLive()
        }
        binding.pdfInvertSwitch.visibility = if (isPdf) View.VISIBLE else View.GONE
        binding.pdfInvertSwitch.isChecked = settings.pdfNightInvert
        binding.pdfInvertSwitch.setOnCheckedChangeListener { _, checked ->
            settings.pdfNightInvert = checked
            onLive()
        }
        binding.pdfAutoCropSwitch.visibility = if (isPdf) View.VISIBLE else View.GONE
        binding.pdfAutoCropSwitch.isChecked = settings.pdfAutoCrop
        binding.pdfAutoCropSwitch.setOnCheckedChangeListener { _, checked ->
            settings.pdfAutoCrop = checked
            onLive()
        }
        buildThemes()
        buildSwatches()
        updateBrightnessLabel()
        dialog.setOnDismissListener { onSave() }
    }

    fun show() {
        dialog.show()
        runCatching {
            dialog.behavior.skipCollapsed = true
            dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
    }

    fun dismiss() {
        dialog.dismiss()
    }

    private fun buildThemes() {
        binding.themeRow.removeAllViews()
        for (theme in ReaderThemes.presets) {
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(3), dp(6), dp(3))
                isClickable = true
            }
            val preview = TextView(activity).apply {
                text = "Aa"
                gravity = Gravity.CENTER
                setTextColor(Fmt.hexColor(theme.foreground, Color.DKGRAY))
                textSize = 15f
                background = GradientDrawable().apply {
                    setColor(Fmt.hexColor(theme.background, Color.WHITE))
                    cornerRadius = dp(10).toFloat()
                    if (theme.id == settings.themeId) {
                        setStroke(dp(2), Fmt.hexColor(theme.accent, Color.GRAY))
                    } else {
                        setStroke(dp(1), 0x338D8171)
                    }
                }
            }
            val label = TextView(activity).apply {
                text = theme.name
                textSize = 9f
                gravity = Gravity.CENTER
                setTextColor(activity.getColor(R.color.muted))
                setPadding(0, dp(4), 0, 0)
            }
            item.addView(preview, LinearLayout.LayoutParams(dp(70), dp(38)))
            item.addView(label)
            item.setOnClickListener {
                settings.themeId = theme.id
                settings.backgroundColor = theme.background
                settings.textColor = theme.foreground
                selectedBg = theme.background
                selectedText = theme.foreground
                buildThemes()
                buildSwatches()
                onLive()
            }
            binding.themeRow.addView(item)
        }
    }

    private fun buildSwatches() {
        binding.bgColorRow.removeAllViews()
        for (color in BG_COLORS) {
            binding.bgColorRow.addView(swatch(color, selectedBg == color) {
                selectedBg = color
                settings.backgroundColor = color
                settings.themeId = "custom"
                if (isDark(color)) settings.textColor = "#D3CEC4" else if (settings.textColor == "#D3CEC4") settings.textColor = "#332D25"
                selectedText = settings.textColor
                buildThemes()
                buildSwatches()
                onLive()
            })
        }
        binding.bgColorRow.addView(customSwatch { value ->
            selectedBg = value
            settings.backgroundColor = value
            settings.themeId = "custom"
            buildThemes()
            buildSwatches()
            onLive()
        })

        binding.textColorRow.removeAllViews()
        for (color in TEXT_COLORS) {
            binding.textColorRow.addView(swatch(color, selectedText == color) {
                selectedText = color
                settings.textColor = color
                settings.themeId = "custom"
                buildThemes()
                buildSwatches()
                onLive()
            })
        }
        binding.textColorRow.addView(customSwatch { value ->
            selectedText = value
            settings.textColor = value
            settings.themeId = "custom"
            buildThemes()
            buildSwatches()
            onLive()
        })
    }

    private fun swatch(color: String, selected: Boolean, onClick: () -> Unit): View {
        val view = View(activity)
        val size = dp(30)
        val params = LinearLayout.LayoutParams(size, size).apply {
            marginEnd = dp(10)
        }
        view.layoutParams = params
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Fmt.hexColor(color, Color.WHITE))
            if (selected) {
                setStroke(dp(3), activity.getColor(R.color.accent))
            } else {
                setStroke(dp(1), 0x338D8171)
            }
        }
        view.setOnClickListener { onClick() }
        return view
    }

    private fun customSwatch(onPick: (String) -> Unit): View {
        val text = TextView(activity).apply {
            text = "+"
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(R.color.ink_soft))
            textSize = 16f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(R.color.card))
                setStroke(dp(1), activity.getColor(R.color.line))
            }
            setOnClickListener {
                showHexDialog { value -> onPick(value) }
            }
        }
        text.layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) }
        return text
    }

    private fun showHexDialog(onPick: (String) -> Unit) {
        val input = android.widget.EditText(activity).apply {
            hint = "#RRGGBB"
            setText("#")
            setSingleLine(true)
            setTextColor(activity.getColor(R.color.ink))
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
            .setTitle("自定义颜色")
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val value = input.text.toString().trim()
                if (Regex("^#[0-9a-fA-F]{6}$").matches(value)) onPick(value)
            }
            .show()
    }

    private fun updateBrightnessLabel() {
        binding.brightnessValue.text =
            if (settings.brightness < 0f) "跟随系统" else "${(settings.brightness * 100).roundToInt()}%"
    }

    private fun isDark(color: String): Boolean {
        val c = Fmt.hexColor(color, Color.WHITE)
        val luminance = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0
        return luminance < 0.42
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        private val BG_COLORS = listOf("#F4EAD6", "#CFE6CD", "#FAF9F5", "#EAD9B8", "#E9E7E2", "#1B1C1E", "#000000")
        private val TEXT_COLORS = listOf("#332D25", "#1F1F1F", "#5B4636", "#7A6A55", "#D3CEC4", "#FFFFFF")
    }
}
