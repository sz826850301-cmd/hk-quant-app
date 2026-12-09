package com.hkquant.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var store: PortfolioStore
    private lateinit var contentContainer: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private var currentTab = 0
    private var lastScan: ScanResult? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PortfolioStore(this)
        requestNotificationPermission()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F5F7FA"))
        }

        // 顶部标题栏
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1565C0"))
            setPadding(40, 48, 40, 28)
        }
        header.addView(TextView(this).apply {
            text = "港股半自动量化助手"
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        })
        header.addView(TextView(this).apply {
            text = "CCI(14)>200 + RSI(21)>70 + 1.5x放量 | 5仓 | C趋势"
            setTextColor(Color.parseColor("#BBDEFB"))
            textSize = 12f
        })
        root.addView(header)

        // 状态与进度条
        statusText = TextView(this).apply {
            text = "点击下方「立即扫描」获取最新港股信号"
            setPadding(36, 20, 36, 8)
            textSize = 13f
            setTextColor(Color.parseColor("#37474F"))
        }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = View.GONE
            setPadding(36, 0, 36, 8)
        }
        root.addView(statusText)
        root.addView(progressBar)

        // 主滚动内容区
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 12, 28, 28)
        }
        scroll.addView(contentContainer)
        root.addView(scroll)

        // 底部导航栏
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            elevation = 12f
            setPadding(16, 12, 16, 16)
        }
        val tabNames = listOf("信号扫描", "持仓管理", "设置监控")
        tabNames.forEachIndexed { idx, label ->
            val btn = MaterialButton(this).apply {
                text = label
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = 8
                    marginEnd = 8
                }
                setOnClickListener {
                    currentTab = idx
                    renderTab()
                }
            }
            nav.addView(btn)
        }
        root.addView(nav)

        setContentView(root)
        renderTab()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    private fun renderTab() {
        contentContainer.removeAllViews()
        when (currentTab) {
            0 -> renderScanTab()
            1 -> renderPositionsTab()
            2 -> renderSettingsTab()
        }
    }

    private fun makeCard(): MaterialCardView = MaterialCardView(this).apply {
        radius = 24f
        cardElevation = 4f
        setCardBackgroundColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 24 }
    }

    private fun renderScanTab() {
        val universe = store.getUniverse()
        val scanBtn = MaterialButton(this).apply {
            text = "立即扫描港股 (${universe.size} 只)"
            textSize = 15f
            setPadding(24, 28, 24, 28)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 24 }
            setOnClickListener { triggerScan() }
        }
        contentContainer.addView(scanBtn)

        val res = lastScan
        if (res == null) {
            val card = makeCard()
            card.addView(TextView(this).apply {
                text = "当前资金设定：HK\$ ${String.format("%,.0f", store.getCapital())}
" +
                    "最小成交额过滤：HK\$ ${String.format("%,.0f", store.getMinTurnover() / 10000)} 万/日
" +
                    "当前持仓：${store.getPositions().size} / 5 仓

点击上方按钮即可实时拉取 Yahoo Finance 日K数据并计算 CCI/RSI/放量信号。"
                setPadding(32, 32, 32, 32)
                textSize = 14f
                setTextColor(Color.parseColor("#455A64"))
            })
            contentContainer.addView(card)
            return
        }

        if (res.exitAlerts.isNotEmpty()) {
            val alertCard = makeCard().apply { setCardBackgroundColor(Color.parseColor("#FFEBEE")) }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 28, 32, 28) }
            box.addView(TextView(this).apply {
                text = "持仓卖出 / 止损警报 (${res.exitAlerts.size})"
                setTextColor(Color.parseColor("#C62828"))
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            })
            res.exitAlerts.forEach { a ->
                box.addView(TextView(this).apply {
                    text = "• ${a.code} [${a.level}]：${a.reason}"
                    setTextColor(Color.parseColor("#B71C1C"))
                    textSize = 14f
                    setPadding(0, 10, 0, 0)
                })
            }
            alertCard.addView(box)
            contentContainer.addView(alertCard)
        }

        if (res.buySignals.isEmpty()) {
            val emptyCard = makeCard()
            emptyCard.addView(TextView(this).apply {
                text = if (store.getPositions().size >= 5) {
                    "最新交易日 ${res.latestDate}：当前已满 5 仓，按规则跳过新买入扫描。"
                } else {
                    "最新交易日 ${res.latestDate}：今日无新增买入信号（已扫描 ${res.scannedCount} 只，剩余 ${5 - store.getPositions().size} 仓可用）。"
                }
                setPadding(32, 32, 32, 32)
                textSize = 14f
            })
            contentContainer.addView(emptyCard)
        } else {
            res.buySignals.forEach { s ->
                val card = makeCard()
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 28, 32, 28) }
                val sl = s.close - 2.0 * s.atr14
                val tp1 = s.close + 2.0 * s.atr14
                val shares = QuantEngine.suggestedShares(store.getCapital(), s.close)

                box.addView(TextView(this).apply {
                    text = "买入信号：${s.code}  (收 HK\$ ${String.format("%.2f", s.close)})"
                    setTextColor(Color.parseColor("#1B5E20"))
                    textSize = 16f
                    setTypeface(null, Typeface.BOLD)
                })
                box.addView(TextView(this).apply {
                    text = String.format(
                        "CCI(14): %.1f (前值 %.1f)  |  RSI(21): %.1f
量比: %.2fx  |  20日均成交: %.0f万
建议买入: %d 股 (20%%仓位)
初始止损: %.2f  |  +2ATR半仓止盈: %.2f",
                        s.cci14, s.cci14Prev, s.rsi21, s.volRatio, s.amtMa20 / 10000.0, shares, sl, tp1
                    )
                    setTextColor(Color.parseColor("#37474F"))
                    textSize = 13.5f
                    setPadding(0, 12, 0, 16)
                })
                box.addView(MaterialButton(this).apply {
                    text = "我已买入，记入持仓"
                    setOnClickListener { showBuyDialog(s.code, s.close, s.atr14, shares) }
                })
                card.addView(box)
                contentContainer.addView(card)
            }
        }
    }

    private fun triggerScan() {
        progressBar.visibility = View.VISIBLE
        progressBar.max = 100
        progressBar.progress = 0
        statusText.text = "正在拉取 Yahoo Finance 港股日K数据..."

        lifecycleScope.launch {
            val res = QuantEngine.runFullScan(
                universe = store.getUniverse(),
                positions = store.getPositions(),
                minTurnoverHkd = store.getMinTurnover()
            ) { done, total ->
                runOnUiThread {
                    progressBar.progress = (done * 100 / total)
                    statusText.text = "扫描中：$done / $total"
                }
            }
            lastScan = res
            progressBar.visibility = View.GONE
            statusText.text = "完成（最新交易日 ${res.latestDate} | 成功 ${res.scannedCount} 只，失败 ${res.failedCount} 只）"
            renderTab()
        }
    }

    private fun renderPositionsTab() {
        val positions = store.getPositions()
        val addBtn = MaterialButton(this).apply {
            text = "手动录入新持仓 (${positions.size}/5)"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 20 }
            setOnClickListener { showBuyDialog("", 0.0, 0.0, 0) }
        }
        contentContainer.addView(addBtn)

        if (positions.isEmpty()) {
            val card = makeCard()
            card.addView(TextView(this).apply {
                text = "当前空仓（0 / 5）。"
                setPadding(32, 32, 32, 32)
                textSize = 14f
            })
            contentContainer.addView(card)
            return
        }

        positions.forEachIndexed { idx, p ->
            val card = makeCard()
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 28, 32, 28) }
            val snap = lastScan?.snapshots?.get(p.code)
            val pnlStr = if (snap != null) {
                val pct = (snap.close / p.entryPrice - 1.0) * 100.0
                String.format("现价 %.2f (%+.2f%%)", snap.close, pct)
            } else {
                "点击扫描可更新现价"
            }
            box.addView(TextView(this).apply {
                text = "${p.code}  ${if (p.halfSold) "[已半仓保本]" else "[持有全仓]"}"
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            })
            box.addView(TextView(this).apply {
                text = String.format(
                    "买入日: %s  |  成本: %.2f  |  股数: %d
%s
当前止损: %.2f  |  半仓止盈目标: %.2f",
                    p.entryDate, p.entryPrice, p.shares, pnlStr, p.stopLoss, p.tp1Price
                )
                textSize = 13.5f
                setPadding(0, 10, 0, 16)
            })

            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (!p.halfSold) {
                row.addView(MaterialButton(this).apply {
                    text = "半仓止盈"
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 8 }
                    setOnClickListener {
                        positions[idx] = p.copy(
                            shares = p.shares / 2,
                            stopLoss = p.entryPrice * 1.003,
                            halfSold = true
                        )
                        store.savePositions(positions)
                        renderTab()
                    }
                })
            }
            row.addView(MaterialButton(this).apply {
                text = "清仓"
                setBackgroundColor(Color.parseColor("#C62828"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 }
                setOnClickListener {
                    positions.removeAt(idx)
                    store.savePositions(positions)
                    renderTab()
                }
            })
            box.addView(row)
            card.addView(box)
            contentContainer.addView(card)
        }
    }

    private fun showBuyDialog(defCode: String, defPrice: Double, defAtr: Double, defShares: Int) {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val etCode = EditText(this).apply { hint = "股票代码 (如 0700)"; setText(defCode) }
        val etPrice = EditText(this).apply {
            hint = "成交价"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (defPrice > 0) setText(String.format("%.2f", defPrice))
        }
        val etShares = EditText(this).apply {
            hint = "股数"; inputType = InputType.TYPE_CLASS_NUMBER
            if (defShares > 0) setText(defShares.toString())
        }
        val etAtr = EditText(this).apply {
            hint = "ATR14 (留空则按价格5%估算)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (defAtr > 0) setText(String.format("%.3f", defAtr))
        }
        layout.addView(etCode); layout.addView(etPrice); layout.addView(etShares); layout.addView(etAtr)

        AlertDialog.Builder(this)
            .setTitle("记录买入")
            .setView(layout)
            .setPositiveButton("保存") { _, _ ->
                val code = QuantEngine.normalizeHkCode(etCode.text.toString())
                val price = etPrice.text.toString().toDoubleOrNull() ?: return@setPositiveButton
                val shares = etShares.text.toString().toIntOrNull() ?: 100
                val atr = etAtr.text.toString().toDoubleOrNull() ?: (price * 0.05)
                val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                val list = store.getPositions()
                if (list.size < 5) {
                    list.add(
                        Position(
                            code = code,
                            entryDate = today,
                            entryPrice = price,
                            shares = shares,
                            atrEntry = atr,
                            stopLoss = price - 2.0 * atr,
                            tp1Price = price + 2.0 * atr
                        )
                    )
                    store.savePositions(list)
                    currentTab = 1
                    renderTab()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderSettingsTab() {
        val card = makeCard()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }

        val etCap = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(store.getCapital().toInt().toString())
        }
        val etTurn = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((store.getMinTurnover() / 10000.0).toInt().toString())
        }
        val swAuto = Switch(this).apply {
            text = "开启后台定时扫描与通知提醒 (每15分钟)"
            isChecked = store.isAutoScanEnabled()
            setPadding(0, 24, 0, 24)
        }
        val etUni = EditText(this).apply {
            minLines = 3
            setText(store.getUniverse().joinToString(", "))
        }

        box.addView(TextView(this).apply { text = "总资金 (港元):"; textSize = 14f })
        box.addView(etCap)
        box.addView(TextView(this).apply { text = "最小20日日均成交额 (万港元，防小盘股闪崩):"; textSize = 14f; setPadding(0, 20, 0, 0) })
        box.addView(etTurn)
        box.addView(swAuto)
        box.addView(TextView(this).apply { text = "股票池 (逗号分隔，已剔除0011与1333):"; textSize = 14f; setPadding(0, 12, 0, 0) })
        box.addView(etUni)

        box.addView(MaterialButton(this).apply {
            text = "保存设置"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 24 }
            setOnClickListener {
                etCap.text.toString().toDoubleOrNull()?.let { store.setCapital(it) }
                etTurn.text.toString().toDoubleOrNull()?.let { store.setMinTurnover(it * 10000.0) }
                val codes = etUni.text.toString().split(",", "，", " ", "
").filter { it.isNotBlank() }
                if (codes.isNotEmpty()) store.setUniverse(codes)

                val enabled = swAuto.isChecked
                store.setAutoScanEnabled(enabled)
                val wm = WorkManager.getInstance(this@MainActivity)
                if (enabled) {
                    val req = PeriodicWorkRequestBuilder<ScanWorker>(15, TimeUnit.MINUTES).build()
                    wm.enqueueUniquePeriodicWork("hk_quant_scan", ExistingPeriodicWorkPolicy.UPDATE, req)
                } else {
                    wm.cancelUniqueWork("hk_quant_scan")
                }
                Toast.makeText(this@MainActivity, "设置已保存", Toast.LENGTH_SHORT).show()
            }
        })

        card.addView(box)
        contentContainer.addView(card)
    }
}
