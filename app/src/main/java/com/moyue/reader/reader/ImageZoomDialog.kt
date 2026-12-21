package com.moyue.reader.reader

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.moyue.reader.databinding.DialogImageViewerBinding

object ImageZoomDialog {
    fun show(activity: AppCompatActivity, bitmap: Bitmap, title: String = "", recycleOnDismiss: Boolean = true) {
        val binding = DialogImageViewerBinding.inflate(LayoutInflater.from(activity))
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(binding.root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        binding.imageTitle.text = title
        binding.imageZoom.fitMode = ImageZoomView.FitMode.CENTER
        binding.imageZoom.setImageBitmap(bitmap)
        binding.imageZoom.onTapOutsideImage = { dialog.dismiss() }
        binding.imageClose.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener {
            binding.imageZoom.clearImage()
            if (recycleOnDismiss && !bitmap.isRecycled) bitmap.recycle()
        }
        dialog.show()
    }
}
