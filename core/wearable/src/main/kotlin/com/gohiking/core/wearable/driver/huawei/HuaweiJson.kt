package com.gohiking.core.wearable.driver.huawei

/**
 * **最小 JSON**（有序写入 + 解析）。
 *
 * ## 为什么自己写
 *
 * `:core:wearable` **没有 JSON 依赖**（只有 coroutines / hilt / timber）⇒ 而 HiChain 的
 * deviceAuth 报文**就是 JSON** ⇒ 要么加依赖，要么手写。
 * ⇒ 手写：**且必须手写** —— 协议要求 JSON 的**字段顺序逐字节固定**
 * （真机抓包的 step1 / step2 / step4 三步字段顺序**各不相同**！），
 * 任何按「Map 排序」或「对象序列化」的通用库都会**破坏字节一致性**。
 */
internal sealed interface HuaweiJsonValue {

    /** 字符串值。 */
    data class Str(val value: String) : HuaweiJsonValue

    /** 数字值（**保留原始字面量** ⇒ 往返不丢精度、不改写法）。 */
    data class Num(val raw: String) : HuaweiJsonValue {
        constructor(value: Long) : this(value.toString())

        /** 整数值（不是整数 ⇒ null）。 */
        val long: Long? get() = raw.toLongOrNull()
    }

    /** 布尔值。 */
    data class Bool(val value: Boolean) : HuaweiJsonValue

    /** JSON `null`。 */
    data object Null : HuaweiJsonValue

    /** 数组。 */
    data class Arr(val items: List<HuaweiJsonValue>) : HuaweiJsonValue

    /** 对象（**字段顺序即输出顺序** ⇒ 逐字节可控）。 */
    data class Obj(val entries: List<Pair<String, HuaweiJsonValue>>) : HuaweiJsonValue {
        /** 取字段（没有 ⇒ null）。 */
        operator fun get(key: String): HuaweiJsonValue? =
            entries.firstOrNull { it.first == key }?.second

        /** 取子对象（没有或不是对象 ⇒ null）。 */
        fun obj(key: String): Obj? = get(key) as? Obj

        /** 取字符串（没有或不是字符串 ⇒ null）。 */
        fun str(key: String): String? = (get(key) as? Str)?.value

        /** 取整数（没有或不是整数 ⇒ null）。 */
        fun long(key: String): Long? = (get(key) as? Num)?.long
    }
}

/**
 * JSON 的**写出与解析**（纯逻辑 ⇒ 可 JVM 单测）。
 */
internal object HuaweiJson {

    /**
     * 写出（**紧凑格式**：无空格 ⇒ 与真机抓包逐字节一致）。
     */
    fun render(value: HuaweiJsonValue): String = when (value) {
        is HuaweiJsonValue.Str -> "\"" + escape(value.value) + "\""
        is HuaweiJsonValue.Num -> value.raw
        is HuaweiJsonValue.Bool -> value.value.toString()
        is HuaweiJsonValue.Null -> "null"
        is HuaweiJsonValue.Arr -> value.items.joinToString(",", "[", "]") { render(it) }
        is HuaweiJsonValue.Obj ->
            value.entries.joinToString(",", "{", "}") { (key, item) ->
                "\"" + escape(key) + "\":" + render(item)
            }
    }

    /**
     * 解析（**只支持 HiChain 用到的子集**：对象 / 数组 / 字符串 / 数字 / 布尔）。
     *
     * @return 根对象；**格式非法 ⇒ null**（不抛异常）。
     */
    fun parse(text: String): HuaweiJsonValue.Obj? {
        val parser = Parser(text)
        val value = parser.parseValue() ?: return null
        parser.skipWhitespace()
        if (!parser.atEnd()) return null
        return value as? HuaweiJsonValue.Obj
    }

    /** 字符串转义（JSON 规范要求的最小集）。 */
    private fun escape(value: String): String {
        val out = StringBuilder(value.length + 8)
        for (char in value) {
            when (char) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (char < ' ') {
                    out.append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(char)
                }
            }
        }
        return out.toString()
    }

    /** 递归下降解析器。 */
    private class Parser(private val text: String) {

        private var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun parseValue(): HuaweiJsonValue? {
            skipWhitespace()
            if (index >= text.length) return null
            return when (text[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()?.let { HuaweiJsonValue.Str(it) }
                't' -> literal("true")?.let { HuaweiJsonValue.Bool(true) }
                'f' -> literal("false")?.let { HuaweiJsonValue.Bool(false) }
                'n' -> if (literal("null") == true) HuaweiJsonValue.Null else null
                else -> parseNumber()
            }
        }

        private fun literal(literal: String): Boolean? {
            if (!text.startsWith(literal, index)) return null
            index += literal.length
            return true
        }

        private fun parseObject(): HuaweiJsonValue.Obj? {
            index++ // '{'
            val entries = mutableListOf<Pair<String, HuaweiJsonValue>>()
            skipWhitespace()
            if (index < text.length && text[index] == '}') {
                index++
                return HuaweiJsonValue.Obj(entries)
            }
            while (true) {
                skipWhitespace()
                val key = parseString() ?: return null
                skipWhitespace()
                if (index >= text.length || text[index] != ':') return null
                index++
                val value = parseValue() ?: return null
                entries += key to value
                skipWhitespace()
                if (index >= text.length) return null
                when (text[index]) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return HuaweiJsonValue.Obj(entries)
                    }
                    else -> return null
                }
            }
        }

        private fun parseArray(): HuaweiJsonValue.Arr? {
            index++ // '['
            val items = mutableListOf<HuaweiJsonValue>()
            skipWhitespace()
            if (index < text.length && text[index] == ']') {
                index++
                return HuaweiJsonValue.Arr(items)
            }
            while (true) {
                val value = parseValue() ?: return null
                items += value
                skipWhitespace()
                if (index >= text.length) return null
                when (text[index]) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return HuaweiJsonValue.Arr(items)
                    }
                    else -> return null
                }
            }
        }

        private fun parseString(): String? {
            if (index >= text.length || text[index] != '"') return null
            index++
            val out = StringBuilder()
            while (index < text.length) {
                val char = text[index++]
                when (char) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (index >= text.length) return null
                        when (val escape = text[index++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (index + 4 > text.length) return null
                                val code = text.substring(index, index + 4).toIntOrNull(16) ?: return null
                                index += 4
                                out.append(code.toChar())
                            }
                            else -> return null
                        }
                    }
                    else -> out.append(char)
                }
            }
            return null
        }

        private fun parseNumber(): HuaweiJsonValue.Num? {
            val start = index
            if (index < text.length && (text[index] == '-' || text[index] == '+')) index++
            while (index < text.length && (text[index].isDigit() || text[index] == '.' ||
                    text[index] == 'e' || text[index] == 'E' || text[index] == '-' || text[index] == '+')
            ) {
                index++
            }
            if (index == start) return null
            return HuaweiJsonValue.Num(text.substring(start, index))
        }
    }
}
