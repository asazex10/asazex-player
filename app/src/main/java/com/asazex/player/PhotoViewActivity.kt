package com.asazex.player

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.asazex.player.databinding.ActivityPhotoBinding
import java.io.File

class PhotoViewActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityPhotoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path.isNullOrEmpty() || !File(path).exists()) {
            finish()
            return
        }
        binding.photoView.setImageBitmap(BitmapFactory.decodeFile(path))
        binding.photoBack.setOnClickListener { finish() }
        binding.photoView.setOnClickListener { finish() }
    }

    companion object {
        const val EXTRA_PATH = "extra_photo_path"
    }
}
