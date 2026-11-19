package com.gohiking.feature.health

import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianLayerModel
import com.patrykandpatrick.vico.core.cartesian.data.LineCartesianLayerModel
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import com.patrykandpatrick.vico.core.common.data.MutableExtraStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **Vico 2.1.4 的图层模型形状回归**（2026-11-19 真机症状：「健康页曲线横轴全塌」）。
 *
 * ## ⚠⚠ 这个测试钉死的是 **Vico 的 API 语义**（不是我们的曲线算法）
 *
 * `javap` 实测（Vico 2.1.4，`core-2.1.4.aar` 里的 `classes.jar`）：
 *
 * 1. `com.patrykandpatrick.vico.core.cartesian.data.LineCartesianLayerModelKt`：
 *    `public static final void lineSeries(CartesianChartModelProducer$Transaction, Function1<BuilderScope, Unit>)`
 *    ⇒ `lineSeries { … }` 是**事务的扩展函数**；
 * 2. 它的字节码是
 *    `Companion.partial(block)` → `Transaction.add(partial)`
 *    ⇒ **每调用一次 `lineSeries` 就追加一个「图层模型」（Partial）**；
 * 3. `CartesianChartModelProducer$Transaction.add` 的字节码是 `newPartials.add(partial)` ⇒ **追加**；
 * 4. `CartesianChartModelProducer.getModel(...)` 把**每个 partial** `complete` 成
 *    **一个图层模型** ⇒ `CartesianChartModel.models.size == partials.size`；
 * 5. `CartesianChart.forEachWithLayer` / `consume` 给**每个图层**分配**恰好一个**图层模型
 *    （`models.filterIsInstance<LineCartesianLayerModel>().firstOrNull()` 后 `models.remove(model)`）
 *    ⇒ **图层只有 1 个时，只有 `models[0]` 会被画**，其余**静默丢掉**；
 * 6. `LineCartesianLayerModel$BuilderScope.series(Collection, Collection)` 的字节码是
 *    `series.add(新列表)` ⇒ **追加** ⇒ 一个 `lineSeries { }` 里可以放**多条线**。
 *
 * ⇒ ⇒ **结论**：`lineSeries { }` 的个数 = **图层模型**的个数（= 图层数上限）；
 * `series(...)` 的个数 = **同一个图层里的线**的个数。
 *
 * ## ⚠ 为什么用反射读 `newPartials`
 *
 * - `CartesianChartModelProducer.Transaction` 的**构造器是 `internal`** ⇒ 造不出来；
 * - Vico 也**没有公开**「读回事务里的 partial」的接口。
 * ⇒ ⇒ 这里在 `runTransaction` 的作用域里**把事务本身截下来**，再反射读它的私有字段
 * ⇒ **只在本测试里用**（生产代码不许反射）。
 */
class HealthVicoLayerModelTest {

    /** Vico 的模型生产者（`Transaction` 是它的**内部类** ⇒ 只能通过它造）。 */
    private val producer = CartesianChartModelProducer()

    /** 反射读事务里已追加的**图层模型**（partial）。 */
    private fun partialsOf(transaction: CartesianChartModelProducer.Transaction): List<CartesianLayerModel.Partial> {
        val field = CartesianChartModelProducer.Transaction::class.java
            .getDeclaredField("newPartials")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(transaction) as List<CartesianLayerModel.Partial>
    }

    /** 把 partial 变成真正的图层模型（= Vico 内部 `getModel` 干的事）。 */
    private fun complete(partial: CartesianLayerModel.Partial): LineCartesianLayerModel =
        partial.complete(MutableExtraStore()) as LineCartesianLayerModel

    /**
     * 在一个真实的事务里跑 [block]，并把**事务本身**截下来。
     *
     * ⚠ `runTransaction` 是 suspend ⇒ 用 `runBlocking` 跑（Vico 内部用 `Dispatchers.Default`）。
     */
    private fun transactionOf(block: CartesianChartModelProducer.Transaction.() -> Unit):
        CartesianChartModelProducer.Transaction {
        var captured: CartesianChartModelProducer.Transaction? = null
        runBlocking {
            producer.runTransaction {
                captured = this
                block()
            }
        }
        return requireNotNull(captured) { "runTransaction 没有跑起来" }
    }

    /** 三段数据（模拟「缺测处切段」的结果）。 */
    private val segments = listOf(
        listOf(1_764_393_600_000.0 to 85.125, 1_764_395_800_000.0 to 94.0),
        listOf(1_764_401_400_000.0 to 76.08, 1_764_403_200_000.0 to 75.83),
        listOf(1_764_405_000_000.0 to 79.06),
    )

    @Test
    fun `旧写法 每段一个 lineSeries 会变成多个图层模型 只有一个图层时只画第一段`() {
        val transaction = transactionOf {
            // ⚠⚠ **旧写法**（0.9.3 / 0.9.4 的 `WearMetricChart`（**已删除**）就是这样）：每段一个 `lineSeries`
            segments.forEach { segment ->
                lineSeries {
                    series(
                        x = segment.map { it.first },
                        y = segment.map { it.second },
                    )
                }
            }
        }

        val partials = partialsOf(transaction)
        assertEquals(
            "每段一个 lineSeries ⇒ 每个段变成**一个图层模型**",
            3,
            partials.size,
        )

        // ⚠⚠ 而健康页的图表只有 `rememberLineCartesianLayer()` **一个图层**
        //   ⇒ `CartesianChart.forEachWithLayer` 只会把 `models[0]` 交给它 ⇒ **其余两段被丢掉**
        //   ⇒ 真机表现：横轴只剩第一段的时间跨度、线画成贴着顶的一条平线。
        val first = complete(partials.first())
        assertEquals("第一段只有 2 个点", 2, first.series.first().size)
        assertEquals(
            "第一段的 x 只覆盖 00:00~00:30（真机症状「横轴没有跨度」）",
            listOf(1_764_393_600_000.0, 1_764_395_800_000.0),
            first.series.first().map { it.x },
        )
        assertEquals("第一段的 x 起点", 1_764_393_600_000.0, first.minX, 0.0)
        assertEquals("第一段的 x 终点", 1_764_395_800_000.0, first.maxX, 0.0)
    }

    @Test
    fun `新写法 一个 lineSeries 多次 series 变成一个图层模型里的多条线`() {
        val transaction = transactionOf {
            // ⚠⚠ **新写法**（本仓库现在用的）：**一个** `lineSeries` + **每段一次** `series(...)`
            lineSeries {
                segments.forEach { segment ->
                    series(
                        x = segment.map { it.first },
                        y = segment.map { it.second },
                    )
                }
            }
        }

        val partials = partialsOf(transaction)
        assertEquals("一个 lineSeries ⇒ 只有**一个**图层模型", 1, partials.size)

        val layer = complete(partials.first())
        assertEquals("这个图层里有 3 条线（3 段）", 3, layer.series.size)
        assertEquals(
            "第 1 条线的 x",
            listOf(1_764_393_600_000.0, 1_764_395_800_000.0),
            layer.series[0].map { it.x },
        )
        assertEquals(
            "第 3 条线的 x",
            listOf(1_764_405_000_000.0),
            layer.series[2].map { it.x },
        )
        assertEquals(
            "第 1 条线的 y",
            listOf(85.125, 94.0),
            layer.series[0].map { it.y },
        )
        // ⚠⚠ **关键**：图层模型的 x 范围横跨**所有段** ⇒ 横轴有跨度（真机症状消失）
        assertEquals("图层的 x 起点 = 第一段起点", 1_764_393_600_000.0, layer.minX, 0.0)
        assertEquals("图层的 x 终点 = 最后一段终点", 1_764_405_000_000.0, layer.maxX, 0.0)
    }

    @Test
    fun `一条线都没有时 Vico 会抛异常 所以生产代码必须先判空`() {
        val transaction = transactionOf {
            lineSeries { /* 一条线都没有 */ }
        }

        val partials = partialsOf(transaction)
        assertEquals("仍然是一个图层模型（只是里面没线）", 1, partials.size)

        val error = runCatching { complete(partials.first()) }.exceptionOrNull()
        assertNotNull("必须抛异常", error)
        assertTrue(
            "异常的说明必须点明「至少要一条序列」（实际=${error?.message}）",
            error?.message?.contains("At least one series") == true,
        )
    }
}
