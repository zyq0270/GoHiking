package com.gohiking.core.wearable.driver.ble

/**
 * **连接超时**（纯常量 ⇒ 可 JVM 单测）。
 *
 * ## 为什么集中在这里
 *
 * 真机实测：GATT 连接真实耗时 **1~3 s** ⇒ 上限 **8 s** 留足余量。
 * ⚠ 此前逐台探测时的上限是 **30 s** ⇒ 5 台已配对设备 = **150 s**（配对页根本没法用）。
 *
 * ⚠ **不要把超时散落到各驱动里** —— 散落 = N 份各自漂移的 magic number
 * （D-37：一个口径）。RFCOMM 的超时也放这里，将来同一处改。
 */
object ConnectTimeouts {

    /** GATT 连接超时上限：真实连接 1~3 s ⇒ 8 s 留足余量（**唯一改这一处**）。 */
    const val GATT_CONNECT_MS: Long = 8_000L

    /** RFCOMM 连接超时上限。 */
    const val RFCOMM_CONNECT_MS: Long = 8_000L
}
