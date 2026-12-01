// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.media

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.media.MediaRepository
import com.gohiking.core.database.entity.MediaIndexEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 照片地图页（P-12）状态。
 * - 权限：媒体读取（Android 13+ READ_MEDIA_IMAGES/VIDEO）+ 精确位置 ACCESS_MEDIA_LOCATION（F-MEDIA-04/05）；
 *   未授权 → photos = null，页面显示引导卡片（F-MEDIA-04 按需申请即在此页）；
 * - 扫描：进入页面增量扫描（F-MEDIA-08/09），进度条展示；
 * - 数据：located（有 GCJ-02 坐标）交给 Screen 用 MediaClusterer 聚类（zoom 相关，纯函数）。
 */
data class PhotoMapUiState(
    /** null = 无媒体权限（显示引导）；非 null = 已授权后的有坐标媒体 */
    val photos: List<MediaIndexEntity>? = null,
    val scanning: Boolean = false,
    val scanDone: Int = 0,
    val scanTotal: Int = 0,
    /** 未授 ACCESS_MEDIA_LOCATION 的照片数量（F-MEDIA-05 提示） */
    val approximateCount: Int = 0,
    /**
     * 本次扫描**读到**的媒体总数（含没有位置的）。
     * 与 [photos] 的差值 = 「手机里有、但位置读不到」的条数 —— 用来区分
     * 「手机里没有带 GPS 的照片」与「位置被系统挡住了」（2026-11-10 真机反馈）。
     */
    val scannedTotal: Int = 0,
    /**
     * 本次**未做删除同步**（有表查询失败或部分授权 ⇒ 扫描结果不完整）。
     *
     * ⚠ 第三轮审阅修复（N-DATA-05）：跳过原因此前只留在日志里，UI 无法向用户解释
     *   「为什么照片看着没更新」⇒ 回传这个标志让页面弹一次性说明。
     */
    val deletionSyncSkipped: Boolean = false,
)

class PhotoMapViewModel(
    private val mediaRepository: MediaRepository,
    private val appContext: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(PhotoMapUiState())
    val state: StateFlow<PhotoMapUiState> = _state.asStateFlow()

    private var scanJob: Job? = null

    /**
     * 开始扫描。[force] = true 时忽略增量指纹、全量重读 EXIF（用户手动「重新扫描」）。
     *
     * 幂等：已在扫且非 force 时直接返回；force 会取消进行中的扫描重来。
     */
    fun startScan(force: Boolean = false): Unit {
        if (scanJob?.isActive == true) {
            if (!force) return
            scanJob?.cancel()
        }
        if (!force && _state.value.photos != null) return
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(scanning = true) }
            try {
                // N-57：原实现用 runCatching 吞掉 rescan 异常，且 located() 在 try 之外裸调。
                // 一旦扫描或读取抛异常，scanning 会永远停在 true、photos 永远停在 null，
                // 页面卡在「扫描中」且无任何错误提示。这里改成显式 try/catch/finally：
                // 异常落日志，finally 保证 scanning 一定复位。
                val result = mediaRepository.rescan(appContext, force) { p ->
                    _state.update { it.copy(scanDone = p.scanned, scanTotal = p.total) }
                }
                val located = mediaRepository.located()
                val approx = located.count { it.isApproximate }
                _state.update {
                    it.copy(
                        photos = located,
                        approximateCount = approx,
                        scannedTotal = result.scanned,
                        // ⚠ 第三轮审阅修复（N-DATA-05）：删除同步被跳过时回传标志，
                        //   让页面能向用户解释「为什么照片看着没更新」。
                        deletionSyncSkipped = result.deletionSyncSkipped,
                    )
                }
                Timber.i(
                    "媒体扫描完成：共 %d 条，重读 %d 条，定位 %d 条，模糊 %d 条",
                    result.scanned, result.reread, result.located, result.approximate,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.e(t, "媒体扫描失败")
                // 扫描失败也要给出终态：空列表 + 页面显示「无照片」，而不是永远转圈
                _state.update { it.copy(photos = emptyList(), approximateCount = 0) }
            } finally {
                _state.update { it.copy(scanning = false) }
            }
        }
    }

    /**
     * 媒体权限就绪后调用（含重启本页时已授权的情形），幂等。
     *
     * ⚠ **不要**在这里按「上次扫过」跳过：精确位置权限（ACCESS_MEDIA_LOCATION）可能
     * 是后来才授的，此时必须重扫才能把照片的经纬度读出来 —— 增量扫描靠
     * `media_index.scanTrusted` 自己判断哪些行需要重读（见 [MediaScanner]）。
     */
    fun onPermissionGranted(): Unit {
        if (_state.value.photos != null || scanJob?.isActive == true) return
        startScan()
    }

    override fun onCleared(): Unit {
        scanJob?.cancel()
        super.onCleared()
    }
}
