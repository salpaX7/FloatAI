package com.fanzx.floatai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var status: TextView
    private val pickModel = 1

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }

        val key = EditText(this).apply {
            hint = "Gemini API key"
            setText(prefs.getString("key", ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val model = EditText(this).apply {
            hint = "Gemini model"
            setText(prefs.getString("model", AiEngine.DEFAULT_MODEL))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        status = TextView(this)

        fun button(label: String, action: () -> Unit) =
            Button(this).apply {
                text = label
                setOnClickListener { action() }
            }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
            addView(key)
            addView(model)
            addView(button("Save settings") {
                prefs.edit()
                    .putString("key", key.text.toString().trim())
                    .putString("model", model.text.toString().trim())
                    .apply()
                toast("Saved")
            })
            addView(button("Grant overlay permission") {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            })
            addView(button("Pick local model (.task)") {
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    },
                    pickModel
                )
            })
            addView(button("Start overlay") {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    toast("Grant overlay permission first")
                } else {
                    startForegroundService(Intent(this@MainActivity, OverlayService::class.java))
                }
            })
            addView(button("Stop overlay") {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            })
            addView(status)
        }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    override fun onResume() {
        super.onResume()
        refresh("")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickModel || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }.orEmpty()
        val template = if (name.contains("qwen", ignoreCase = true)) "chatml" else "gemma"
        getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("template", template).apply()
        refresh("Copying model, wait...")
        thread {
            val msg = try {
                val tmp = File(filesDir, "model.tmp")
                contentResolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out, 1 shl 20) }
                }
                val target = File(filesDir, AiEngine.MODEL_FILE)
                target.delete()
                tmp.renameTo(target)
                "Model installed. Restart the overlay to load it."
            } catch (e: Exception) {
                "Copy failed: ${e.message}"
            }
            runOnUiThread { refresh(msg) }
        }
    }

    private fun refresh(note: String) {
        val m = File(filesDir, AiEngine.MODEL_FILE)
        val modelInfo = if (m.exists()) "${m.length() / 1_000_000} MB" else "none"
        val template = getSharedPreferences("cfg", MODE_PRIVATE).getString("template", "gemma")
        status.text = "Overlay permission: ${Settings.canDrawOverlays(this)}\nLocal model: $modelInfo ($template)\n$note"
    }
}
