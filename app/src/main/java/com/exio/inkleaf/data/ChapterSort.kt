package com.exio.inkleaf.data

/** 章节文件名的自然排序：把文件名拆成数字段与非数字段，按段比较。 这样 "2.pdf" 会排在 "10.pdf" 之前，"3.5.pdf" 排在 "4.pdf" 之前。 */
object ChapterSort {

    fun compareNatural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val numericA = a[i].isDigit()
            val numericB = b[j].isDigit()
            val endA = a.chunkEnd(i, numericA)
            val endB = b.chunkEnd(j, numericB)
            val cmp = when {
                numericA && numericB -> a.number(i, endA).compareTo(b.number(j, endB))
                endA - i == endB - j && a.regionMatches(i, b, j, endA - i) -> 0
                else -> a.substring(i, endA).compareTo(b.substring(j, endB), ignoreCase = true)
            }
            if (cmp != 0) return cmp
            i = endA
            j = endB
        }
        return (a.length - i).compareTo(b.length - j)
    }

    private fun String.chunkEnd(start: Int, numeric: Boolean): Int {
        var end = start + 1
        while (end < length && this[end].isDigit() == numeric) end++
        return end
    }

    private fun String.number(start: Int, end: Int): Long {
        // Up to 18 decimal digits always fit. Preserve the original overflow rule for longer runs.
        if (end - start > 18) return substring(start, end).toLongOrNull() ?: 0L
        var value = 0L
        for (i in start until end) value = value * 10 + this[i].digitToInt()
        return value
    }
}
