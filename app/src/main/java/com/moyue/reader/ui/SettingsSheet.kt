package com.moyue.reader.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.moyue.reader.R
import com.moyue.reader.data.ReaderSettings
import com.moyue.reader.data.TapAction
import com.moyue.reader.data.TapActionIcons
import com.moyue.reader.databinding.SheetSettingsBinding
import kotlin.math.roundToInt

class SettingsSheet(
    private val activity: AppCompatActivity,
    private val settings: ReaderSettings,
    private val onLive: () -> Unit,
    private val onCommit: () -> Unit,
    private val onBookInfo: () -> Unit,
    private val onPreviewZones: () -> Unit,
    private val onRestore: () -> Unit,
    private val onImportFont: () -> Unit = {},
    private val onEngineToggled: () -> Unit = {}
) {
    private val binding = SheetSettingsBinding.inflate(LayoutInflater.from(activity))
    private val dialog = BottomSheetDialog(activity)

    init {
        dialog.setContentView(binding.root)
        val height = (activity.resources.displayMetrics.heightPixels * 0.84f).toInt()
        binding.root.layoutParams = android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            height
        )
        runCatching {
            dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        binding.settingsClose.setOnClickListener { dialog.dismiss() }
        setupSliders()
        setupFontFamily()
        setupTaps()
        binding.justifySwitch.isChecked = settings.justify
        binding.justifySwitch.setOnCheckedChangeListener { _, checked ->
            settings.justify = checked
            changed()
        }
        binding.swipeTurnSwitch.isChecked = settings.swipePageTurn
        binding.swipeTurnSwitch.setOnCheckedChangeListener { _, checked ->
            settings.swipePageTurn = checked
            onCommit()
        }
        binding.volumeKeySwitch.isChecked = settings.volumeKeyPageTurn
        binding.volumeKeySwitch.setOnCheckedChangeListener { _, checked ->
            settings.volumeKeyPageTurn = checked
            onCommit()
        }
        binding.keepScreenSwitch2.isChecked = settings.keepScreenOn
        binding.keepScreenSwitch2.setOnCheckedChangeListener { _, checked ->
            settings.keepScreenOn = checked
            onCommit()
        }
        binding.previewZones.setOnClickListener { onPreviewZones() }
        binding.settingsBookInfo.setOnClickListener { onBookInfo() }
        binding.settingsRestore.setOnClickListener {
            MaterialAlertDialogBuilder(activity)
                .setMessage("恢复默认的排版、阅读主题与九宫格动作？")
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.restore_defaults) { _, _ ->
                    val fresh = ReaderSettings()
                    settings.fontSize = fresh.fontSize
                    settings.lineHeight = fresh.lineHeight
                    settings.letterSpacing = fresh.letterSpacing
                    settings.imageScale = fresh.imageScale
                    settings.marginH = fresh.marginH
                    settings.marginV = fresh.marginV
                    settings.fontFamily = fresh.fontFamily
                    settings.textColor = fresh.textColor
                    settings.backgroundColor = fresh.backgroundColor
                    settings.themeId = fresh.themeId
                    settings.justify = fresh.justify
                    settings.textIndent = fresh.textIndent
                    settings.paragraphSpacing = fresh.paragraphSpacing
                    settings.readingMode = fresh.readingMode
                    settings.scrollChapterNav = fresh.scrollChapterNav
                    settings.edgeBrightnessGesture = fresh.edgeBrightnessGesture
                    settings.pinchFontSizeGesture = fresh.pinchFontSizeGesture
                    settings.nativeTxtEngine = fresh.nativeTxtEngine
                    settings.hideSystemBars = fresh.hideSystemBars
                    settings.brightness = fresh.brightness
                    settings.pageAnimation = fresh.pageAnimation
                    settings.keepScreenOn = fresh.keepScreenOn
                    settings.tapActions = fresh.tapActions
                    settings.tapZoneEnabled = fresh.tapZoneEnabled
                    settings.swipePageTurn = fresh.swipePageTurn
                    settings.volumeKeyPageTurn = fresh.volumeKeyPageTurn
                    settings.showFooterInfo = fresh.showFooterInfo
                    settings.pdfNightInvert = fresh.pdfNightInvert
                    settings.pdfAutoCrop = fresh.pdfAutoCrop
                    settings.customFontPath = fresh.customFontPath
                    settings.customFontName = fresh.customFontName
                    refreshAll()
                    onRestore()
                }
                .show()
        }
        dialog.setOnDismissListener { onCommit() }
        refreshAll()
    }

    fun show() {
        dialog.show()
        // 设置页内部有很长的 ScrollView。允许 BottomSheet 跟手下滑会在
        // “滚到列表底部再往上滚”时误触发 dismiss，因此关闭拖拽关闭，
        // 只保留右上角关闭按钮和系统返回键。
        runCatching {
            dialog.behavior.isDraggable = false
            dialog.behavior.skipCollapsed = true
            dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
    }

    fun dismiss() {
        dialog.dismiss()
    }

    private fun setupSliders() {
        attach(binding.fontSizeSeek) { p ->
            settings.fontSize = 12f + p / 10f
            if (settings.fontSize > 40f) settings.fontSize = 40f
            binding.fontSizeValue.text = String.format("%.0f", settings.fontSize)
            changed()
        }
        attach(binding.lineHeightSeek) { p ->
            settings.lineHeight = 1.2f + p / 100f
            binding.lineHeightValue.text = String.format("%.2f", settings.lineHeight)
            changed()
        }
        attach(binding.letterSpacingSeek) { p ->
            settings.letterSpacing = p / 100f
            binding.letterSpacingValue.text = String.format("%.2f", settings.letterSpacing)
            changed()
        }
        attach(binding.imageSizeSeek) { p ->
            settings.imageScale = 30 + p
            binding.imageSizeValue.text = "${settings.imageScale}%"
            changed()
        }
        attach(binding.marginHSeek) { p ->
            settings.marginH = 8 + (p / 10f).roundToInt()
            binding.marginHValue.text = "${settings.marginH} dp"
            changed()
        }
        attach(binding.marginVSeek) { p ->
            settings.marginV = 8 + (p / 10f).roundToInt()
            binding.marginVValue.text = "${settings.marginV} dp"
            changed()
        }
        attach(binding.paragraphSpacingSeek) { p ->
            settings.paragraphSpacing = p / 100f
            binding.paragraphSpacingValue.text = String.format("%.2fem", settings.paragraphSpacing)
            changed()
        }
        binding.indentSwitch.setOnCheckedChangeListener { _, checked ->
            settings.textIndent = checked
            onCommit()
        }
        binding.scrollModeSwitch.setOnCheckedChangeListener { _, checked ->
            val old = settings.readingMode
            settings.readingMode = if (checked) "scroll" else "page"
            binding.scrollChapterNavSwitch.isEnabled = checked
            if (old != settings.readingMode && settings.nativeTxtEngine) {
                onEngineToggled()
            } else {
                onCommit()
            }
        }
        binding.scrollChapterNavSwitch.setOnCheckedChangeListener { _, checked ->
            settings.scrollChapterNav = checked
            onCommit()
        }
        binding.nativeTxtSwitch.setOnCheckedChangeListener { _, checked ->
            if (settings.nativeTxtEngine != checked) {
                settings.nativeTxtEngine = checked
                onEngineToggled()
            }
        }
        binding.edgeBrightnessSwitch.setOnCheckedChangeListener { _, checked ->
            settings.edgeBrightnessGesture = checked
            onCommit()
        }
        binding.pinchFontSizeSwitch.setOnCheckedChangeListener { _, checked ->
            settings.pinchFontSizeGesture = checked
            onCommit()
        }
    }

    private fun attach(seekBar: SeekBar, onChange: (Int) -> Unit) {
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                onCommit()
            }
        })
    }

    private fun setupFontFamily() {
        updateFontUi()
        binding.importFontBtn.setOnClickListener { onImportFont() }
        binding.fontGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            when (checkedId) {
                R.id.fontSans -> {
                    settings.fontFamily = "sans"
                    changed()
                }
                R.id.fontCustom -> {
                    if (settings.customFontPath.isBlank() || !java.io.File(settings.customFontPath).isFile) {
                        updateFontUi()
                        onImportFont()
                    } else {
                        settings.fontFamily = "custom"
                        changed()
                    }
                }
                else -> {
                    settings.fontFamily = "serif"
                    changed()
                }
            }
        }
    }

    fun refreshCustomFont() {
        updateFontUi()
    }

    private fun updateFontUi() {
        val hasCustom = settings.customFontPath.isNotBlank() && java.io.File(settings.customFontPath).isFile
        binding.customFontStatus.text = if (hasCustom) {
            "已导入：${settings.customFontName.ifBlank { java.io.File(settings.customFontPath).name }}"
        } else {
            "可导入本机 .ttf / .otf 字体"
        }
        val checked = when (settings.fontFamily) {
            "sans" -> R.id.fontSans
            "custom" -> if (hasCustom) R.id.fontCustom else R.id.fontSerif
            else -> R.id.fontSerif
        }
        binding.fontGroup.check(checked)
    }

    private fun setupTaps() {
        binding.tapGrid.removeAllViews()
        for (i in 0 until 9) {
            val action = TapAction.from(settings.tapActions.getOrNull(i))
            val cell = TextView(activity).apply {
                text = "${TapActionIcons.short(action)}\n${action.label}"
                gravity = Gravity.CENTER
                textSize = 10f
                setTextColor(activity.getColor(R.color.ink_soft))
                background = GradientDrawable().apply {
                    setColor(activity.getColor(R.color.card))
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), activity.getColor(R.color.line))
                }
            }
            val params = GridLayout.LayoutParams(
                GridLayout.spec(i / 3),
                GridLayout.spec(i % 3, 1f)
            ).apply {
                width = 0
                height = dp(56)
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
            cell.layoutParams = params
            cell.setOnClickListener { showTapMenu(cell, i) }
            binding.tapGrid.addView(cell)
        }
    }

    private fun showTapMenu(anchor: View, index: Int) {
        val popup = PopupMenu(activity, anchor)
        val current = TapAction.from(settings.tapActions.getOrNull(index))
        TapAction.entries.forEachIndexed { i, action ->
            popup.menu.add(0, i, i, action.label).isCheckable = true
            popup.menu.findItem(i)?.isChecked = action == current
        }
        popup.setOnMenuItemClickListener { item ->
            val action = TapAction.entries[item.itemId]
            while (settings.tapActions.size < 9) settings.tapActions.add(TapAction.NONE.name)
            settings.tapActions[index] = action.name
            setupTaps()
            onCommit()
            true
        }
        popup.show()
    }

    private fun changed() {
        onLive()
    }

    private fun refreshAll() {
        binding.fontSizeSeek.progress = ((settings.fontSize - 12f) * 10).roundToInt().coerceIn(0, 280)
        binding.lineHeightSeek.progress = ((settings.lineHeight - 1.2f) * 100).roundToInt().coerceIn(0, 140)
        binding.letterSpacingSeek.progress = (settings.letterSpacing * 100).roundToInt().coerceIn(0, 300)
        binding.imageSizeSeek.progress = (settings.imageScale - 30).coerceIn(0, 70)
        binding.marginHSeek.progress = ((settings.marginH - 8) * 10).coerceIn(0, 520)
        binding.marginVSeek.progress = ((settings.marginV - 8) * 10).coerceIn(0, 780)
        binding.fontSizeValue.text = String.format("%.0f", settings.fontSize)
        binding.lineHeightValue.text = String.format("%.2f", settings.lineHeight)
        binding.letterSpacingValue.text = String.format("%.2f", settings.letterSpacing)
        binding.imageSizeValue.text = "${settings.imageScale}%"
        binding.marginHValue.text = "${settings.marginH} dp"
        binding.marginVValue.text = "${settings.marginV} dp"
        binding.paragraphSpacingSeek.progress = (settings.paragraphSpacing * 100).roundToInt().coerceIn(0, 180)
        binding.paragraphSpacingValue.text = String.format("%.2fem", settings.paragraphSpacing)
        binding.justifySwitch.isChecked = settings.justify
        binding.indentSwitch.isChecked = settings.textIndent
        binding.scrollModeSwitch.isChecked = settings.readingMode == "scroll"
        binding.scrollChapterNavSwitch.isChecked = settings.scrollChapterNav
        binding.scrollChapterNavSwitch.isEnabled = settings.readingMode == "scroll"
        binding.nativeTxtSwitch.isChecked = settings.nativeTxtEngine
        binding.swipeTurnSwitch.isChecked = settings.swipePageTurn
        binding.edgeBrightnessSwitch.isChecked = settings.edgeBrightnessGesture
        binding.pinchFontSizeSwitch.isChecked = settings.pinchFontSizeGesture
        binding.volumeKeySwitch.isChecked = settings.volumeKeyPageTurn
        binding.keepScreenSwitch2.isChecked = settings.keepScreenOn
        updateFontUi()
        setupTaps()
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
