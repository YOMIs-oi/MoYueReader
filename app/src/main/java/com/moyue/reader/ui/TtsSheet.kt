package com.moyue.reader.ui

import android.view.LayoutInflater
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.moyue.reader.R
import com.moyue.reader.data.ReaderSettings
import com.moyue.reader.databinding.SheetTtsBinding

class TtsSheet(
    private val activity: AppCompatActivity,
    private val settings: ReaderSettings,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onStop: () -> Unit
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
                com.moyue.reader.data.Store.saveSettings()
            }
        })
        dialog.setOnDismissListener {
            com.moyue.reader.data.Store.saveSettings()
        }
    }

    fun show() {
        dialog.show()
    }

    fun setStatus(text: String) {
        binding.ttsStatus.text = text
    }

    fun dismiss() {
        dialog.dismiss()
    }
}
