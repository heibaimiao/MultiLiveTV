package com.heibaimiao.multilivetv.player

/** Lower sorts first. Goldfish/ranchu emulator decoders often emit a black surface. */
object PlaybackCodecRank {
    fun sortKey(codecName: String, hardwareAccelerated: Boolean): Int {
        val name = codecName.lowercase()
        return when {
            "goldfish" in name || "ranchu" in name -> 2
            hardwareAccelerated -> 0
            else -> 1
        }
    }
}
