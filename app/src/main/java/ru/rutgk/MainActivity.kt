package ru.rutgk

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val manager = ProxyPoolManager()
    private val bg = Executors.newSingleThreadExecutor()
    private var foundList: List<MtProxy> = emptyList()
    private var currentIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("rutgk_prefs", MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F131A"))
            setPadding(36, 52, 36, 36)
        }

        root.addView(TextView(this).apply {
            text = "РуТГК — быстрая проверка"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })

        val sourcesInput = EditText(this).apply {
            hint = "Вставь ссылки на списки прокси (GitHub raw) или tg://proxy..."
            setHintTextColor(Color.parseColor("#7D8DA6"))
            setTextColor(Color.WHITE)
            setText(prefs.getString("saved_sources", ""))
            minLines = 3
            setBackgroundColor(Color.parseColor("#1B2230"))
            setPadding(20, 20, 20, 20)
        }
        root.addView(sourcesInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 20 })

        val status = TextView(this).apply {
            text = "Список сохраняется автоматически. Отвалился прокси — просто жми «Проверить»."
            setTextColor(Color.parseColor("#AFC1DB"))
            setPadding(0, 20, 0, 16)
        }

        val scanBtn = Button(this).apply { text = "Проверить и найти рабочий" }
        val openBtn = Button(this).apply {
            text = "Подключить в Telegram"
            isEnabled = false
        }
        val nextBtn = Button(this).apply {
            text = "Следующий рабочий прокси"
            isEnabled = false
        }

        root.addView(scanBtn)
        root.addView(openBtn)
        root.addView(nextBtn)
        root.addView(status)

        fun updateSelected() {
            if (foundList.isEmpty()) {
                openBtn.isEnabled = false
                nextBtn.isEnabled = false
                return
            }
            val p = foundList[currentIndex % foundList.size]
            val tlsTag = if (p.isFakeTls) " [FakeTLS]" else ""
            status.text = "Живой ${currentIndex + 1}/${foundList.size}: ${p.server}:${p.port} (${p.pingMs} мс)$tlsTag"
            openBtn.isEnabled = true
            nextBtn.isEnabled = foundList.size > 1
        }

        scanBtn.setOnClickListener {
            val raw = sourcesInput.text.toString()
            prefs.edit().putString("saved_sources", raw).apply()

            scanBtn.isEnabled = false
            status.text = "Загружаю список и проверяю..."
            bg.execute {
                val direct = manager.parseProxies(raw)
                val urls = raw.lines().filter { it.trim().startsWith("http") && !it.contains("t.me/proxy") }
                val fetched = if (urls.isNotEmpty()) manager.fetchFromSources(urls) else emptyList()
                val all = (direct + fetched).distinctBy { "${it.server}:${it.port}:${it.secret}" }

                if (all.isEmpty()) {
                    runOnUiThread {
                        status.text = "Не найдено ссылок tg://proxy или t.me/proxy."
                        scanBtn.isEnabled = true
                    }
                    return@execute
                }

                val working = manager.findWorking(all) { done, total, ok ->
                    runOnUiThread {
                        status.text = "Проверено $done/$total • живых: $ok"
                    }
                }
                runOnUiThread {
                    foundList = working
                    currentIndex = 0
                    scanBtn.isEnabled = true
                    if (working.isEmpty()) {
                        status.text = "Ни один из ${all.size} прокси не ответил. Нажми «Проверить» позже или добавь другой список."
                    }
                    updateSelected()
                }
            }
        }

        openBtn.setOnClickListener {
            val p = foundList.getOrNull(currentIndex % foundList.size) ?: return@setOnClickListener
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.toTgUri())))
            }.onFailure {
                status.text = "Не удалось открыть Telegram."
            }
        }

        nextBtn.setOnClickListener {
            if (foundList.isNotEmpty()) {
                currentIndex = (currentIndex + 1) % foundList.size
                updateSelected()
            }
        }

        setContentView(root)
    }

    override fun onDestroy() {
        super.onDestroy()
        bg.shutdownNow()
    }
}
