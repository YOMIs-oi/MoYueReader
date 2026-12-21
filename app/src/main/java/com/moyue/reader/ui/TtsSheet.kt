package com.moyue.reader.ui

import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.moyue.reader.R
import com.moyue.reader.data.ReaderSettings
import com.moyue.reader.data.Store
import com.moyue.reader.databinding.SheetTtsBinding

class TtsSheet(
    private val activity: AppCompatActivity,
    private val settings: ReaderSettings,
    private var selectedTimerMode: Int,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onStop: () -> Unit,
    private val onTimerSelected: (Int) -> Unit
) {
    private val binding = SheetTtsBinding.inflate(LayoutInflater.from(activity))
    private val dialog = BottomSheetDialog(activity)

    init {
        dialog.setContentView(binding.root)
        binding.ttsClose.setOnClickListener { dialog.dismiss() }
        binding.ttsPlay.setOnClickListener { onPlay() }
        binding.ttsPause.setOnClickListener { onPause() }
        binding.ttsStop.setOnClickListener { onStop() }
        binding.ttsSpeedSeek.progress = ((settings.ttsSpeed - 0.5f) * 100).toInt().coerceIn(0, 170)
        binding.ttsSpeedValue.text = String.format("%.1fx", settings.ttsSpeed)
        binding.ttsSpeedSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    settings.ttsSpeed = 0.5f + progress / 100f
                    binding.ttsSpeedValue.text = String.format("%.1fx", settings.ttsSpeed)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                Store.saveSettings()
            }
        })
        dialog.setOnDismissListener {
            Store.saveSettings()
        }
        buildTimerChips()
    }

    private fun buildTimerChips() {
        binding.ttsTimerRow.removeAllViews()
        val options = listOf(
            TIMER_OFF to "关闭",
            15 to "15 分钟",
            30 to "30 分钟",
            60 to "60 分钟",
            TIMER_CHAPTER to "读完本章"
        )
        binding.ttsTimerValue.text = options.firstOrNull { it.first == selectedTimerMode }?.second ?: "关闭"
        val density = activity.resources.displayMetrics.density
        for ((mode, label) in options) {
            val chip = TextView(activity).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding((14 * density).toInt(), (6 * density).toInt(), (14 * density).toInt(), (6 * density).toInt())
                background = ContextCompat.getDrawable(activity, R.drawable.bg_chip)
                setTextColor(ContextCompat.getColorStateList(activity, R.color.chip_text))
                isSelected = mode == selectedTimerMode
                setOnClickListener {
                    selectedTimerMode = mode
                    buildTimerChips()
                    onTimerSelected(mode)
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (34 * density).toInt()
            ).apply { marginEnd = (8 * density).toInt() }
            binding.ttsTimerRow.addView(chip, lp)
        }
    }

    fun show() {
        dialog.show()
    }

    fun setStatus(text: String) {
        binding.ttsStatus.text = text
    }

    fun setTimerLabel(text: String) {
        binding.ttsTimerValue.text = text
    }

    fun dismiss() {
        dialog.dismiss()
    }

    companion object {
        const val TIMER_OFF = 0
        const val TIMER_CHAPTER = -1
    }
}
