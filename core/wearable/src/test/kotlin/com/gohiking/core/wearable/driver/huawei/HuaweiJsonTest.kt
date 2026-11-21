package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiJson] —— **手写 JSON 编解码器**的单元测试（**纯 JVM**）。
 *
 * ## ⚠⚠ 为什么必须有这一份（审查修复：STD-1-04 / STD-2-02）
 *
 * - `HuaweiJson.kt` 是 **238 行**手写的 JSON 写出 + **递归下降**解析器
 *   ⇒ 之前**只被真实帧间接覆盖**（⇒ 改坏了要等真机才暴露）；
 * - ⇒ ⇒ 本文件把它的**契约**逐条钉死。
 *
 * ## ⭐ 这组测试要钉死的红线
 *
 * | # | 钉死的点 | 反向验证（改动必须让这些测试变红） |
 * |---|---|---|
 * | 1 | **字段顺序逐字节固定**（协议要求） | 换成「Map 排序 / 通用库序列化」⇒ 黄金向量全红 |
 * | 2 | **转义**（引号 / 反斜杠 / 控制字符） | 不转义 ⇒ 表侧解析失败 ⇒ 握手直接挂 |
 * | 3 | **斜杠**：写出**不转义**、解析**接受** `\/` | 乱转义 ⇒ 报文与抓包逐字节不一致 |
 * | 4 | **递归下降**：嵌套对象 / 数组 / 空对象 | 只支持一层 ⇒ step1 的嵌套 `payload` 解析不出来 |
 * | 5 | **数值 / 布尔 / null** | 数值当字符串 ⇒ `operationCode` 读不出来 |
 * | 6 | **非法 JSON ⇒ null**（不抛异常） | 抛异常 ⇒ 脏回包把整条握手搞崩（PRD 红线） |
 * | 7 | **往返一致**（render → parse ⇒ 同结构） | 写出与解析不对称 ⇒ 字段悄悄丢 |
 */
class HuaweiJsonTest {

    // ------------------------------------------------------------------ ① 写出：转义

    @Test
    fun `双引号被转义成反斜杠双引号`() {
        // ⚠⚠ 不转义 ⇒ 表侧的 JSON 解析器会把字符串提前截断 ⇒ 字段全丢
        assertEquals("\"a\\\"b\"", HuaweiJson.render(HuaweiJsonValue.Str("a\"b")))
    }

    @Test
    fun `反斜杠被转义成两个反斜杠`() {
        assertEquals("\"a\\\\b\"", HuaweiJson.render(HuaweiJsonValue.Str("a\\b")))
    }

    @Test
    fun `控制字符被转义成短写法或 u 写法`() {
        assertEquals("\"a\\nb\"", HuaweiJson.render(HuaweiJsonValue.Str("a\nb")))
        assertEquals("\"a\\rb\"", HuaweiJson.render(HuaweiJsonValue.Str("a\rb")))
        assertEquals("\"a\\tb\"", HuaweiJson.render(HuaweiJsonValue.Str("a\tb")))
        assertEquals("\"a\\bb\"", HuaweiJson.render(HuaweiJsonValue.Str("a\bb")))
        // ⚠ 审查修复：JSON 的转义写法是 `\f`（**不是** `\u000c`）⇒ 期望值是「反斜杠 + f」两个字符
        // ⚠ **其余控制字符**（< 0x20）走 `\u00XX` 写法
        assertEquals("\"a\\fb\"", HuaweiJson.render(HuaweiJsonValue.Str("a\u000Cb")))
        assertEquals("\"\\u0001\"", HuaweiJson.render(HuaweiJsonValue.Str("\u0001")))
        assertEquals("\"\\u001f\"", HuaweiJson.render(HuaweiJsonValue.Str("\u001f")))
    }

    @Test
    fun `斜杠写出时不被转义`() {
        // ⚠ 官方 App 的报文里斜杠是**原样**的 ⇒ 写出时多转义 ⇒ 与抓包逐字节不一致
        assertEquals("\"a/b\"", HuaweiJson.render(HuaweiJsonValue.Str("a/b")))
    }

    @Test
    fun `字段顺序逐字节固定 不按 map 排序`() {
        val obj = HuaweiJsonValue.Obj(
            listOf(
                "z" to HuaweiJsonValue.Num(1),
                "a" to HuaweiJsonValue.Num(2),
                "m" to HuaweiJsonValue.Num(3),
            ),
        )

        // ⚠⚠ **协议要求字段顺序逐字节固定** ⇒ 绝不能被「Map 排序」改掉
        assertEquals("{\"z\":1,\"a\":2,\"m\":3}", HuaweiJson.render(obj))
    }

    // ------------------------------------------------------------------ ② 写出：值类型

    @Test
    fun `数值按原始字面量写出 不改写法`() {
        // ⚠ 保留原始字面量 ⇒ 往返不丢精度、不改写法
        assertEquals("492", HuaweiJson.render(HuaweiJsonValue.Num("492")))
        assertEquals("1.5", HuaweiJson.render(HuaweiJsonValue.Num("1.5")))
        assertEquals("-7", HuaweiJson.render(HuaweiJsonValue.Num(-7L)))
        assertEquals("0", HuaweiJson.render(HuaweiJsonValue.Num(0L)))
    }

    @Test
    fun `布尔与 null 的写法`() {
        assertEquals("true", HuaweiJson.render(HuaweiJsonValue.Bool(true)))
        assertEquals("false", HuaweiJson.render(HuaweiJsonValue.Bool(false)))
        assertEquals("null", HuaweiJson.render(HuaweiJsonValue.Null))
    }

    @Test
    fun `数组与空对象`() {
        assertEquals(
            "[1,2,3]",
            HuaweiJson.render(
                HuaweiJsonValue.Arr(
                    listOf(HuaweiJsonValue.Num(1), HuaweiJsonValue.Num(2), HuaweiJsonValue.Num(3)),
                ),
            ),
        )
        assertEquals("[]", HuaweiJson.render(HuaweiJsonValue.Arr(emptyList())))
        assertEquals("{}", HuaweiJson.render(HuaweiJsonValue.Obj(emptyList())))
    }

    // ------------------------------------------------------------------ ③ 解析

    @Test
    fun `解析出嵌套对象与数组`() {
        val json = HuaweiJson.parse("{\"a\":{\"b\":[1,{\"c\":\"x\"}]},\"d\":true,\"e\":null,\"f\":-12}")

        assertTrue("必须解析成功", json != null)
        val root = requireNotNull(json)
        val a = requireNotNull(root.obj("a"))
        val arr = requireNotNull(a["b"] as? HuaweiJsonValue.Arr)
        assertEquals(2, arr.items.size)
        assertEquals(1L, requireNotNull((arr.items[0] as HuaweiJsonValue.Num).long))
        val inner = requireNotNull(arr.items[1] as? HuaweiJsonValue.Obj)
        assertEquals("x", inner.str("c"))
        assertEquals(true, (root["d"] as HuaweiJsonValue.Bool).value)
        assertEquals(HuaweiJsonValue.Null, root["e"])
        assertEquals(-12L, requireNotNull(root.long("f")))
    }

    @Test
    fun `解析空对象`() {
        val root = requireNotNull(HuaweiJson.parse("{}"))

        assertTrue("空对象没有字段", root.entries.isEmpty())
        assertNull("空对象里取不到字段", root.str("x"))
        assertNull("空对象里取不到子对象", root.obj("x"))
    }

    @Test
    fun `解析转义序列`() {
        val root = requireNotNull(HuaweiJson.parse("{\"k\":\"a\\\"b\\\\c\\/d\\ne\\tfA\"}"))

        assertEquals("a\"b\\c/d\ne\tfA", root.str("k"))
    }

    @Test
    fun `解析数值与布尔与 null`() {
        val root = requireNotNull(
            HuaweiJson.parse("{\"i\":492,\"d\":1.5,\"neg\":-12,\"t\":true,\"f\":false,\"n\":null}"),
        )

        assertEquals(492L, requireNotNull(root.long("i")))
        // ⚠ **不是整数 ⇒ long 取不到**（但原始字面量保留）
        assertNull("小数不是整数", root.long("d"))
        assertEquals("1.5", (root["d"] as HuaweiJsonValue.Num).raw)
        assertEquals(-12L, requireNotNull(root.long("neg")))
        assertEquals(true, (root["t"] as HuaweiJsonValue.Bool).value)
        assertEquals(false, (root["f"] as HuaweiJsonValue.Bool).value)
        assertEquals(HuaweiJsonValue.Null, root["n"])
    }

    @Test
    fun `取字段的类型不对时返回 null 而不是崩`() {
        val root = requireNotNull(HuaweiJson.parse("{\"a\":\"text\",\"b\":{\"c\":1}}"))

        assertNull("字符串不是对象", root.obj("a"))
        assertNull("对象不是字符串", root.str("b"))
        assertNull("对象不是整数", root.long("b"))
        assertNull("没有这个键", root.str("zzz"))
    }

    // ------------------------------------------------------------------ ④ 非法 JSON（失败路径）

    @Test
    fun `非法 JSON 一律返回 null 不抛异常`() {
        // ⚠⚠ **不抛异常**是契约（PRD 红线：脏回包不许把连接搞崩）
        val bad = listOf(
            "",
            "{",
            "}",
            "{\"a\"}",
            "{\"a\":}",
            "{\"a\":1,}",
            "{\"a\" 1}",
            "{a:1}",
            "{\"a\":1}trailing",
            "[1,2]",
            "not json",
            "nul",
            "tru",
            "\"just a string\"",
        )

        for (text in bad) {
            assertNull("非法 JSON 必须返回 null：" + text, HuaweiJson.parse(text))
        }
    }

    @Test
    fun `未闭合的字符串与转义出错都返回 null`() {
        assertNull(HuaweiJson.parse("\"abc"))
        assertNull(HuaweiJson.parse("\"abc\\\""))
        assertNull(HuaweiJson.parse("\"abc\\u00\""))
        assertNull(HuaweiJson.parse("\"abc\\uZZZZ\""))
        assertNull(HuaweiJson.parse("\"abc\\q\""))
    }

    @Test
    fun `根不是对象时返回 null`() {
        // ⚠ `parse` 的契约就是「只回根对象」⇒ 根是数组 ⇒ null
        assertNull(HuaweiJson.parse("[1,2,3]"))
        assertNull(HuaweiJson.parse("\"text\""))
        assertNull(HuaweiJson.parse("42"))
    }

    // ------------------------------------------------------------------ ⑤ 往返一致

    @Test
    fun `写出再解析 结构不变`() {
        val original = HuaweiJsonValue.Obj(
            listOf(
                "authForm" to HuaweiJsonValue.Num(0),
                "payload" to HuaweiJsonValue.Obj(
                    listOf(
                        "isoSalt" to HuaweiJsonValue.Str("404142434445464748494A4B4C4D4E4F"),
                        "peerUserType" to HuaweiJsonValue.Num(0),
                        "nested" to HuaweiJsonValue.Arr(
                            listOf(
                                HuaweiJsonValue.Str("a\"b"),
                                HuaweiJsonValue.Bool(true),
                                HuaweiJsonValue.Null,
                            ),
                        ),
                    ),
                ),
                "message" to HuaweiJsonValue.Num(1),
                "isDeviceLevel" to HuaweiJsonValue.Bool(false),
            ),
        )

        val text = HuaweiJson.render(original)
        val parsed = requireNotNull(HuaweiJson.parse(text))

        // ⚠⚠ **往返后逐字段一致**（写出与解析必须对称 ⇒ 字段不会悄悄丢）
        assertEquals(text, HuaweiJson.render(parsed))
        assertEquals(0L, requireNotNull(parsed.long("authForm")))
        assertEquals(1L, requireNotNull(parsed.long("message")))
        assertEquals(false, (parsed["isDeviceLevel"] as HuaweiJsonValue.Bool).value)
        val payload = requireNotNull(parsed.obj("payload"))
        assertEquals("404142434445464748494A4B4C4D4E4F", payload.str("isoSalt"))
        assertEquals(0L, requireNotNull(payload.long("peerUserType")))
        val nested = requireNotNull(payload["nested"] as? HuaweiJsonValue.Arr)
        assertEquals(3, nested.items.size)
        assertEquals("a\"b", (nested.items[0] as HuaweiJsonValue.Str).value)
        assertEquals(true, (nested.items[1] as HuaweiJsonValue.Bool).value)
        assertEquals(HuaweiJsonValue.Null, nested.items[2])
    }

    @Test
    fun `带转义的字符串往返后原样`() {
        val text = "引号\" 反斜杠\\ 换行\n 制表\t 控制\u0001 斜杠/"
        val rendered = HuaweiJson.render(HuaweiJsonValue.Str(text))

        assertEquals(text, requireNotNull(HuaweiJson.parse("{\"k\":$rendered}")).str("k"))
    }
}
