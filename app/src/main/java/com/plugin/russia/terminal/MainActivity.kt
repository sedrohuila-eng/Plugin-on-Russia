package com.plugin.russia.terminal

import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var output: TextView
    private lateinit var input: EditText
    private lateinit var scrollView: ScrollView
    private lateinit var session: TerminalSession
    private val outputBuffer = SpannableStringBuilder()
    private val history = mutableListOf<String>()
    private var historyIndex = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        output = findViewById(R.id.output)
        input = findViewById(R.id.input)
        scrollView = findViewById(R.id.scrollView)
        val sendBtn = findViewById<Button>(R.id.sendBtn)

        appendBanner()

        session = TerminalSession(
            applicationContext,
            onOutput = { text -> runOnUiThread { appendText(text, COLOR_DEFAULT) } },
            onError = { text -> runOnUiThread { appendText(text, COLOR_ERROR) } },
            onExit = { code -> runOnUiThread { appendText("\n[процесс завершён, код $code]\n", COLOR_DIM) } }
        )

        session.start()

        val submit = {
            val cmd = input.text.toString()
            if (cmd.isNotBlank()) {
                history.add(cmd)
                historyIndex = history.size
            }
            appendText("$ $cmd\n", COLOR_PROMPT)
            session.sendLine(cmd)
            input.setText("")
        }

        sendBtn.setOnClickListener { submit() }
        input.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                submit()
                true
            } else false
        }

        input.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (history.isNotEmpty() && historyIndex > 0) {
                        historyIndex--
                        input.setText(history[historyIndex])
                        input.setSelection(input.text.length)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (historyIndex < history.size - 1) {
                        historyIndex++
                        input.setText(history[historyIndex])
                        input.setSelection(input.text.length)
                    } else {
                        historyIndex = history.size
                        input.setText("")
                    }
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        session.stop()
    }

    private fun appendBanner() {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "?"
        val banner = """
            ╔═══════════════════════════════════════╗
            ║  Plugin on Russia · мини-терминал     ║
            ║  busybox + sh, ABI: $abi
            ║  Введите 'help' или 'busybox --list'  ║
            ╚═══════════════════════════════════════╝
            
        """.trimIndent()
        appendText(banner, COLOR_BANNER)
    }

    private fun appendText(text: CharSequence, color: Int) {
        val start = outputBuffer.length
        outputBuffer.append(text)
        outputBuffer.setSpan(
            ForegroundColorSpan(color),
            start,
            outputBuffer.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        // Trim if buffer too large
        if (outputBuffer.length > MAX_BUFFER) {
            outputBuffer.delete(0, outputBuffer.length - MAX_BUFFER)
        }
        output.text = outputBuffer
        scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    companion object {
        private const val MAX_BUFFER = 200_000
        private const val COLOR_DEFAULT = 0xFFE6E6E6.toInt()
        private const val COLOR_ERROR = 0xFFFF6E6E.toInt()
        private const val COLOR_PROMPT = 0xFF7CFC00.toInt()
        private const val COLOR_BANNER = 0xFF66D9EF.toInt()
        private const val COLOR_DIM = 0xFF888888.toInt()
    }
}
