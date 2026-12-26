package com.seanti.gphotosfreer

enum class What(val text: String) { Everything("Everything"), Photos("Photos"), Videos("Videos"), Shared("From shared albums") }

/** How many files at once suits this phone and its internet right now, and why. */
data class Advice(val atOnce: Int, val why: String)

fun advise(lowMemory: Boolean, wifi: Boolean, uploadKbps: Int?) = when {
    lowMemory -> Advice(2, "this phone has little memory")
    !wifi -> Advice(2, "you're on mobile data")
    uploadKbps != null && uploadKbps in 1..<5_000 -> Advice(2, "your internet is slow right now")
    // On a real phone, 8 made full-size photos about 30% faster than 4 and used about 20 Mbps. Small pictures were the same.
    uploadKbps != null && uploadKbps >= 20_000 -> Advice(8, "your Wi-Fi is fast")
    else -> Advice(4, "you're on Wi-Fi")
}

/** What the user can change. [atOnce]: null for what [advise] recommends. [limitGb]: stop after about this much, or null for everything. */
data class Options(val atOnce: Int? = null, val what: What = What.Everything, val limitGb: Int? = null) {
    fun wants(item: CloudItem) = when (what) {
        What.Everything -> true
        What.Photos -> !item.isVideo
        What.Videos -> item.isVideo
        What.Shared -> !item.owned
    }

    /** The items for this time. The first one always counts, however big it is. */
    fun pick(items: List<CloudItem>): List<CloudItem> {
        val most = limitGb?.let { it * 1_000_000_000L } ?: Long.MAX_VALUE
        var total = 0L
        return items.filter(::wants).takeWhile { item -> (total == 0L || total + item.size <= most).also { total += item.size } }
    }

    fun save() = "${atOnce ?: 0},${what.name},${limitGb ?: 0}"

    companion object {
        val AT_ONCE = listOf(null, 1, 2, 4, 6, 8)
        val LIMITS = listOf(null, 1, 5, 10)

        fun read(saved: String?): Options {
            val parts = saved?.split(",")?.takeIf { it.size == 3 } ?: return Options()
            return Options(parts[0].toIntOrNull()?.takeIf { it in AT_ONCE },
                What.entries.find { it.name == parts[1] } ?: What.Everything, parts[2].toIntOrNull()?.takeIf { it in LIMITS })
        }
    }
}
