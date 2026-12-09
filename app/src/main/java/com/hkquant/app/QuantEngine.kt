package com.hkquant.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

data class Bar(
    val date: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
)

data class StockSnapshot(
    val code: String,
    val date: String,
    val close: Double,
    val cci14: Double,
    val cci14Prev: Double,
    val rsi21: Double,
    val volRatio: Double,
    val amtMa20: Double,
    val atr14: Double,
    val ma10: Double
) {
    fun isBuySignal(minTurnoverHkd: Double): Boolean {
        return cci14Prev <= 200.0 &&
            cci14 > 200.0 &&
            rsi21 > 70.0 &&
            volRatio >= 1.5 &&
            amtMa20 >= minTurnoverHkd
    }
}

data class ExitAlert(
    val code: String,
    val level: String,
    val urgent: Boolean,
    val reason: String,
    val currentPrice: Double
)

data class ScanResult(
    val latestDate: String,
    val scannedCount: Int,
    val failedCount: Int,
    val buySignals: List<StockSnapshot>,
    val exitAlerts: List<ExitAlert>,
    val snapshots: Map<String, StockSnapshot>
)

object QuantEngine {
    // 已剔除退市 0011.HK 与闪崩小盘股 1333.HK，共 79 只核心港股
    val DEFAULT_UNIVERSE = listOf(
        "0005.HK", "0016.HK", "0027.HK", "0175.HK", "0241.HK", "0267.HK",
        "0285.HK", "0288.HK", "0291.HK", "0358.HK", "0386.HK", "0388.HK",
        "0522.HK", "0669.HK", "0688.HK", "0700.HK", "0762.HK", "0823.HK",
        "0857.HK", "0868.HK", "0883.HK", "0909.HK", "0914.HK", "0939.HK",
        "0941.HK", "0960.HK", "0968.HK", "0981.HK", "0992.HK", "1024.HK",
        "1038.HK", "1044.HK", "1088.HK", "1093.HK", "1109.HK", "1113.HK",
        "1177.HK", "1211.HK", "1299.HK", "1347.HK", "1378.HK", "1398.HK",
        "1772.HK", "1810.HK", "1876.HK", "1928.HK", "1929.HK", "1997.HK",
        "2015.HK", "2020.HK", "2269.HK", "2272.HK", "2313.HK", "2318.HK",
        "2319.HK", "2331.HK", "2333.HK", "2382.HK", "2388.HK", "2600.HK",
        "2628.HK", "2688.HK", "2877.HK", "2899.HK", "3690.HK", "3968.HK",
        "3988.HK", "6030.HK", "6618.HK", "6690.HK", "6862.HK", "9618.HK",
        "9633.HK", "9866.HK", "9868.HK", "9888.HK", "9961.HK", "9988.HK",
        "9999.HK"
    )

    fun normalizeHkCode(raw: String): String {
        val c = raw.trim().uppercase()
        val num = if (c.endsWith(".HK")) c.dropLast(3) else c
        return if (num.all { it.isDigit() } && num.isNotEmpty()) {
            val v = num.toInt()
            String.format("%04d.HK", v)
        } else {
            if (c.endsWith(".HK")) c else "$c.HK"
        }
    }

    private fun fetchBars(code: String): List<Bar>? {
        val urlStr = "https://query1.finance.yahoo.com/v8/finance/chart/$code?range=6mo&interval=1d"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android 14; Mobile)")
            }
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            val result = root.getJSONObject("chart").optJSONArray("result")?.optJSONObject(0) ?: return null
            val timestamps = result.optJSONArray("timestamp") ?: return null
            val quote = result.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
            val opens = quote.getJSONArray("open")
            val highs = quote.getJSONArray("high")
            val lows = quote.getJSONArray("low")
            val closes = quote.getJSONArray("close")
            val volumes = quote.getJSONArray("volume")

            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("Asia/Hong_Kong")
            }
            val list = ArrayList<Bar>(timestamps.length())
            for (i in 0 until timestamps.length()) {
                if (closes.isNull(i) || highs.isNull(i) || lows.isNull(i) || opens.isNull(i) || volumes.isNull(i)) continue
                val ts = timestamps.getLong(i) * 1000L
                val c = closes.getDouble(i)
                if (c <= 0.0) continue
                list.add(
                    Bar(
                        date = sdf.format(java.util.Date(ts)),
                        open = opens.getDouble(i),
                        high = highs.getDouble(i),
                        low = lows.getDouble(i),
                        close = c,
                        volume = volumes.getDouble(i)
                    )
                )
            }
            if (list.size < 35) null else list
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun computeSnapshot(code: String, bars: List<Bar>): StockSnapshot? {
        val n = bars.size
        if (n < 35) return null

        val tp = DoubleArray(n) { i -> (bars[i].high + bars[i].low + bars[i].close) / 3.0 }
        val tpMa14 = DoubleArray(n)
        for (i in 13 until n) {
            var sum = 0.0
            for (j in i - 13..i) sum += tp[j]
            tpMa14[i] = sum / 14.0
        }
        val dev = DoubleArray(n) { i -> if (i >= 13) abs(tp[i] - tpMa14[i]) else 0.0 }
        val cci = DoubleArray(n) { Double.NaN }
        for (i in 26 until n) {
            var mdSum = 0.0
            for (j in i - 13..i) mdSum += dev[j]
            val md = mdSum / 14.0
            if (md > 0.0) cci[i] = (tp[i] - tpMa14[i]) / (0.015 * md)
        }

        // Wilder RSI(21)
        var au = 0.0
        var ad = 0.0
        val alpha21 = 1.0 / 21.0
        var rsi21 = Double.NaN
        for (i in 1 until n) {
            val d = bars[i].close - bars[i - 1].close
            val gain = if (d > 0) d else 0.0
            val loss = if (d < 0) -d else 0.0
            if (i == 1) {
                au = gain
                ad = loss
            } else {
                au = alpha21 * gain + (1.0 - alpha21) * au
                ad = alpha21 * loss + (1.0 - alpha21) * ad
            }
            if (i == n - 1 && ad > 0.0) {
                rsi21 = 100.0 - 100.0 / (1.0 + au / ad)
            } else if (i == n - 1 && au > 0.0) {
                rsi21 = 100.0
            }
        }

        // Wilder ATR(14)
        var atr14 = bars[0].high - bars[0].low
        val alpha14 = 1.0 / 14.0
        for (i in 1 until n) {
            val pc = bars[i - 1].close
            val tr = max(
                bars[i].high - bars[i].low,
                max(abs(bars[i].high - pc), abs(bars[i].low - pc))
            )
            atr14 = alpha14 * tr + (1.0 - alpha14) * atr14
        }

        // MA20 Volume & Turnover, MA10 Close
        var vSum = 0.0
        var amtSum = 0.0
        for (i in n - 20 until n) {
            vSum += bars[i].volume
            amtSum += bars[i].close * bars[i].volume
        }
        val vMa20 = vSum / 20.0
        val amtMa20 = amtSum / 20.0
        val volRatio = if (vMa20 > 0.0) bars.last().volume / vMa20 else 0.0

        var cSum10 = 0.0
        for (i in n - 10 until n) cSum10 += bars[i].close
        val ma10 = cSum10 / 10.0

        val last = bars.last()
        val cciNow = cci[n - 1]
        val cciPrev = cci[n - 2]
        if (cciNow.isNaN() || cciPrev.isNaN() || rsi21.isNaN()) return null

        return StockSnapshot(
            code = code,
            date = last.date,
            close = last.close,
            cci14 = cciNow,
            cci14Prev = cciPrev,
            rsi21 = rsi21,
            volRatio = volRatio,
            amtMa20 = amtMa20,
            atr14 = atr14,
            ma10 = ma10
        )
    }

    suspend fun runFullScan(
        universe: List<String>,
        positions: List<Position>,
        minTurnoverHkd: Double,
        onProgress: ((Int, Int) -> Unit)? = null
    ): ScanResult = coroutineScope {
        val allCodes = (universe + positions.map { it.code }).map { normalizeHkCode(it) }.distinct()
        val sem = Semaphore(8)
        var done = 0
        val snapshots = HashMap<String, StockSnapshot>()
        var failed = 0

        val jobs = allCodes.map { code ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val bars = fetchBars(code)
                    val snap = bars?.let { computeSnapshot(code, it) }
                    synchronized(snapshots) {
                        done++
                        if (snap != null) snapshots[code] = snap else failed++
                        onProgress?.invoke(done, allCodes.size)
                    }
                }
            }
        }
        jobs.awaitAll()

        val latestDate = snapshots.values.maxOfOrNull { it.date } ?: "未知"
        val heldCodes = positions.map { normalizeHkCode(it.code) }.toSet()

        val buySignals = if (positions.size >= 5) {
            emptyList()
        } else {
            snapshots.values
                .filter { it.code !in heldCodes && it.date == latestDate && it.isBuySignal(minTurnoverHkd) }
                .sortedByDescending { it.cci14 }
        }

        val exitAlerts = ArrayList<ExitAlert>()
        for (pos in positions) {
            val code = normalizeHkCode(pos.code)
            val snap = snapshots[code] ?: continue
            val px = snap.close
            val pnlPct = (px / pos.entryPrice - 1.0) * 100.0
            when {
                px <= pos.stopLoss -> exitAlerts.add(
                    ExitAlert(code, "硬止损", true, String.format("现价 %.2f 跌破止损 %.2f (%.1f%%)", px, pos.stopLoss, pnlPct), px)
                )
                !pos.halfSold && px >= pos.tp1Price -> exitAlerts.add(
                    ExitAlert(code, "半仓止盈", true, String.format("现价 %.2f 达+2ATR目标 %.2f (+%.1f%%)，建议卖50%%并保本", px, pos.tp1Price, pnlPct), px)
                )
                pos.halfSold && px < snap.ma10 -> exitAlerts.add(
                    ExitAlert(code, "MA10清仓", true, String.format("收盘 %.2f 跌破MA10(%.2f)，次日开盘清仓", px, snap.ma10), px)
                )
            }
        }

        ScanResult(
            latestDate = latestDate,
            scannedCount = snapshots.size,
            failedCount = failed,
            buySignals = buySignals,
            exitAlerts = exitAlerts,
            snapshots = snapshots
        )
    }

    fun suggestedShares(capitalHkd: Double, price: Double): Int {
        val slotBudget = capitalHkd / 5.0
        val raw = floor(slotBudget / price).toInt()
        return (raw / 100) * 100
    }
}
