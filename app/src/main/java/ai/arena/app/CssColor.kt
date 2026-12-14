package ai.arena.app

/**
 * Minimal CSS colour parser for the values returned by `getComputedStyle()`
 * (`rgb(16, 16, 20)` / `rgba(16, 16, 20, 0.4)`) and for `theme-color` metas (`#0b0b0f`).
 */
object CssColor {

    private val HEX = Regex("^#([0-9a-fA-F]{3,8})$")
    private val FUNC = Regex("^rgba?\\(([^)]*)\\)$", RegexOption.IGNORE_CASE)

    private const val MIN_ALPHA = 0.55

    fun parse(value: String?): Int? {
        val raw = value?.trim()?.lowercase() ?: return null
        if (raw.isEmpty() || raw == "transparent" || raw == "none" || raw == "initial") return null
        if (raw.startsWith("#")) return parseHex(raw)
        if (raw.startsWith("rgb")) return parseFunction(raw)
        return null
    }

    private fun parseHex(raw: String): Int? {
        val match = HEX.find(raw) ?: return null
        val hex = match.groupValues[1]
        return when (hex.length) {
            3 -> fromComponents(
                hex.substring(0, 1).toInt(16) * 17,
                hex.substring(1, 2).toInt(16) * 17,
                hex.substring(2, 3).toInt(16) * 17,
                1.0
            )
            4 -> fromComponents(
                hex.substring(0, 1).toInt(16) * 17,
                hex.substring(1, 2).toInt(16) * 17,
                hex.substring(2, 3).toInt(16) * 17,
                hex.substring(3, 4).toInt(16) * 17 / 255.0
            )
            6 -> fromComponents(
                hex.substring(0, 2).toInt(16),
                hex.substring(2, 4).toInt(16),
                hex.substring(4, 6).toInt(16),
                1.0
            )
            8 -> fromComponents(
                hex.substring(0, 2).toInt(16),
                hex.substring(2, 4).toInt(16),
                hex.substring(4, 6).toInt(16),
                hex.substring(6, 8).toInt(16) / 255.0
            )
            else -> null
        }
    }

    private fun parseFunction(raw: String): Int? {
        val body = FUNC.find(raw)?.groupValues?.get(1) ?: return null
        val parts = body.split(',', '/').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 3) return null
        val r = parts[0].toChannel() ?: return null
        val g = parts[1].toChannel() ?: return null
        val b = parts[2].toChannel() ?: return null
        val a = parts.getOrNull(3)?.toAlpha() ?: 1.0
        return fromComponents(r, g, b, a)
    }

    private fun String.toChannel(): Int? {
        val number = toDoubleOrNull() ?: return null
        return (if (endsWith("%")) number / 100.0 * 255.0 else number).toInt().coerceIn(0, 255)
    }

    private fun String.toAlpha(): Double {
        val number = toDoubleOrNull() ?: return 1.0
        return (if (endsWith("%")) number / 100.0 else number).coerceIn(0.0, 1.0)
    }

    private fun fromComponents(r: Int, g: Int, b: Int, a: Double): Int? {
        if (a < MIN_ALPHA) return null
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}