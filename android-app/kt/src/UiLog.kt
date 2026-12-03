package com.openmp.app

import android.util.Log

/** 跨类共享调试输出：只写 logcat，不再落盘到 app_log.txt。 */
object UiLog {
    fun log(m: String) {
        Log.d("OMP", m)
    }
}
