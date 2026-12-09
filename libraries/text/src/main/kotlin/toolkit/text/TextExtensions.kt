package toolkit.text

/** the first `n` code points (python slices count code points, not UTF-16 units) */
fun String.head(n: Int): String = if (length <= n || codePointCount(0, length) <= n) this else substring(0, offsetByCodePoints(0, n))
fun hex(s: String): Long = s.trim().removePrefix("0x").removePrefix("0X").toLong(16)
