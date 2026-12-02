package com.flappedear.vbd.iracing

/**
 * The few session info values the app uses, read from the YAML without a YAML library: each is the
 * first "Key: value" line with that key, or after the [DriverInfo] block's own driver for the car.
 */
data class SessionFacts(
    val trackName: String?,
    val trackDisplayName: String?,
    val trackConfigName: String?,
    val trackId: Int?,
    /** Track centre from the session info, degrees; iRacing's own, not a timing line. */
    val trackLatitude: Double?,
    val trackLongitude: Double?,
    val carName: String?,
    /**
     * How the track's own frame is turned against north, rad (FBBD-536): positions worked out from Yaw
     * lie turned by a quarter turn less than this, anticlockwise, against the map.
     */
    val trackNorthOffset: Double? = null,
    /**
     * Which sim the session is from (FBBD-535): [Iracing], or [AssettoCorsa]; it starts every track id.
     * iRacing's YAML has no such key; a live drive's VBO file of another sim keeps it as "VbdSim".
     */
    val sim: String = Iracing,
) {
    companion object {
        const val Iracing = "ir"
        const val AssettoCorsa = "ac"
        const val SimKey = "VbdSim"

        private val Number = Regex("""-?\d+(?:\.\d+)?""")

        fun of(yaml: String): SessionFacts {
            val lines = yaml.lines()
            fun value(key: String, from: Int = 0): String? = lines.drop(from).firstNotNullOfOrNull { line ->
                val t = line.trimStart().removePrefix("- ")
                if (t.startsWith("$key:")) t.substringAfter(':').trim().ifEmpty { null } else null
            }
            fun number(key: String) = value(key)?.let { Number.find(it)?.value?.toDoubleOrNull() }

            val carIdx = value("DriverCarIdx")?.toIntOrNull()
            val carName = carIdx?.let { idx ->
                val at = lines.indexOfFirst { it.trimStart().removePrefix("- ").trim() == "CarIdx: $idx" }
                if (at >= 0) value("CarScreenName", at) else null
            }
            return SessionFacts(
                trackName = value("TrackName"),
                trackDisplayName = value("TrackDisplayName"),
                trackConfigName = value("TrackConfigName"),
                trackId = value("TrackID")?.toIntOrNull(),
                trackLatitude = number("TrackLatitude"),
                trackLongitude = number("TrackLongitude"),
                carName = carName,
                trackNorthOffset = number("TrackNorthOffset"),
                sim = value(SimKey) ?: Iracing,
            )
        }
    }
}
