package com.hkquant.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Position(
    val code: String,
    val entryDate: String,
    val entryPrice: Double,
    val shares: Int,
    val atrEntry: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val halfSold: Boolean = false
)

class PortfolioStore(context: Context) {
    private val prefs = context.getSharedPreferences("hk_quant_prefs", Context.MODE_PRIVATE)

    fun getCapital(): Double = prefs.getFloat("capital", 200000f).toDouble()
    fun setCapital(v: Double) = prefs.edit().putFloat("capital", v.toFloat()).apply()

    fun getMinTurnover(): Double = prefs.getFloat("min_turnover", 20_000_000f).toDouble()
    fun setMinTurnover(v: Double) = prefs.edit().putFloat("min_turnover", v.toFloat()).apply()

    fun isAutoScanEnabled(): Boolean = prefs.getBoolean("auto_scan", false)
    fun setAutoScanEnabled(enabled: Boolean) = prefs.edit().putBoolean("auto_scan", enabled).apply()

    fun getUniverse(): List<String> {
        val raw = prefs.getString("universe", null) ?: return QuantEngine.DEFAULT_UNIVERSE
        val list = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { QuantEngine.normalizeHkCode(it) }.distinct()
        return if (list.isEmpty()) QuantEngine.DEFAULT_UNIVERSE else list
    }

    fun setUniverse(codes: List<String>) {
        val cleaned = codes.map { QuantEngine.normalizeHkCode(it) }.distinct().joinToString(",")
        prefs.edit().putString("universe", cleaned).apply()
    }

    fun getPositions(): MutableList<Position> {
        val raw = prefs.getString("positions", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableListOf<Position>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                Position(
                    code = o.getString("code"),
                    entryDate = o.getString("entryDate"),
                    entryPrice = o.getDouble("entryPrice"),
                    shares = o.getInt("shares"),
                    atrEntry = o.getDouble("atrEntry"),
                    stopLoss = o.getDouble("stopLoss"),
                    tp1Price = o.getDouble("tp1Price"),
                    halfSold = o.optBoolean("halfSold", false)
                )
            )
        }
        return out
    }

    fun savePositions(list: List<Position>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(JSONObject().apply {
                put("code", p.code)
                put("entryDate", p.entryDate)
                put("entryPrice", p.entryPrice)
                put("shares", p.shares)
                put("atrEntry", p.atrEntry)
                put("stopLoss", p.stopLoss)
                put("tp1Price", p.tp1Price)
                put("halfSold", p.halfSold)
            })
        }
        prefs.edit().putString("positions", arr.toString()).apply()
    }
}
