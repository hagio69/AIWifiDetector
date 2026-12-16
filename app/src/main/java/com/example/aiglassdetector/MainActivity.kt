package com.example.aiglassdetector

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.btnBle).setOnClickListener {
            startActivity(Intent(this, BleScanActivity::class.java))
        }
        findViewById<Button>(R.id.btnWifi).setOnClickListener {
            startActivity(Intent(this, WifiScanActivity::class.java))
        }
        findViewById<Button>(R.id.btnLens).setOnClickListener {
            startActivity(Intent(this, LensDetectActivity::class.java))
        }
    }
}
