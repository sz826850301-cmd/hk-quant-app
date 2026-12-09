package com.hkquant.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.util.Calendar
import java.util.TimeZone

class ScanWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Hong_Kong"))
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val hhmm = cal.get(Calendar.HOUR_OF_DAY) * 100 + cal.get(Calendar.MINUTE)
        // 仅周一至周五 09:30-16:30 运行后台监控
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY || hhmm < 930 || hhmm > 1630) {
            return Result.success()
        }

        val store = PortfolioStore(applicationContext)
        val res = QuantEngine.runFullScan(
            universe = store.getUniverse(),
            positions = store.getPositions(),
            minTurnoverHkd = store.getMinTurnover()
        )

        if (res.exitAlerts.isNotEmpty()) {
            val msg = res.exitAlerts.joinToString("
") { "${it.code} [${it.level}] ${it.reason}" }
            NotificationHelper.notify(applicationContext, 1001, "【港股卖出/止损提醒】", msg, true)
        }
        if (res.buySignals.isNotEmpty() && hhmm >= 1605) {
            val msg = res.buySignals.joinToString("
") {
                String.format("%s 收%.2f | CCI %.0f | 止损 %.2f", it.code, it.close, it.cci14, it.close - 2 * it.atr14)
            }
            NotificationHelper.notify(applicationContext, 1002, "【港股收盘买入信号】", msg, true)
        }
        return Result.success()
    }
}
