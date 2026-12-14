package com.bioaura.art.engine

class BioPacketDecoder {

    companion object {
        const val NOMINAL_GAIN = 35000.0f
    }

    private var lastCounter: Int = -1
    var totalPackets: Long = 0L
        private set
    var lostPackets: Long = 0L
        private set

    fun resetContinuity() {
        lastCounter = -1
        totalPackets = 0L
        lostPackets = 0L
    }

    val packetLossPct: Float
        get() {
            val denom = totalPackets + lostPackets
            return if (denom > 0L) (lostPackets.toFloat() / denom.toFloat()) * 100f else 0f
        }

    data class RawSubSample(
        val respRaw: Int,
        val ecgRaw: Int,
        val ecgMv: Float
    )

    data class DecodedBioPacket(
        val counter: Int,
        val samples: List<RawSubSample>
    )

    data class StatusPacket(
        val tempSkinC: Float?,
        val batteryPct: Int?
    )

    data class ImuPacket(
        val accelX: Float,
        val accelY: Float,
        val accelZ: Float
    )

    fun parseBioPacket(data: ByteArray): DecodedBioPacket? {
        if (data.size < 20) return null

        val counter = data[0].toInt() and 0xFF
        if (lastCounter >= 0) {
            val diff = (counter - lastCounter) and 0xFF
            if (diff in 2..60) {
                lostPackets += (diff - 1)
            }
        }
        lastCounter = counter
        totalPackets++

        fun int24Be(offset: Int): Int {
            val b0 = data[offset].toInt() and 0xFF
            val b1 = data[offset + 1].toInt() and 0xFF
            val b2 = data[offset + 2].toInt() and 0xFF
            var value = (b0 shl 16) or (b1 shl 8) or b2
            if ((value and 0x800000) != 0) {
                value -= 0x1000000
            }
            return value
        }

        val list = listOf(
            RawSubSample(int24Be(1),  int24Be(4),  int24Be(4) / NOMINAL_GAIN),
            RawSubSample(int24Be(7),  int24Be(10), int24Be(10) / NOMINAL_GAIN),
            RawSubSample(int24Be(13), int24Be(16), int24Be(16) / NOMINAL_GAIN)
        )

        return DecodedBioPacket(counter, list)
    }

    fun parseStatusPacket(data: ByteArray): StatusPacket? {
        if (data.size < 2) return null

        val celsiusInt = data[0].toInt() and 0xFF
        val celsiusFrac = (data[1].toInt() and 0xFF) / 256.0f
        val tempCandidate = celsiusInt + celsiusFrac
        val tempSkin = if (tempCandidate in 20.0f..45.0f) tempCandidate else null

        var batteryPct: Int? = null
        if (data.size >= 14) {
            val bLow = data[12].toInt() and 0xFF
            val bHigh = data[13].toInt() and 0xFF
            val mv = bLow or (bHigh shl 8)
            if (mv in 3000..4350) {
                batteryPct = (((mv - 3350f) / (4180f - 3350f)) * 100f).toInt().coerceIn(0, 100)
            }
        }

        return StatusPacket(tempSkin, batteryPct)
    }

    fun parseImuPacket(data: ByteArray): ImuPacket? {
        if (data.size < 6) return null
        fun int16Le(offset: Int): Short {
            val low = data[offset].toInt() and 0xFF
            val high = data[offset + 1].toInt() and 0xFF
            return ((high shl 8) or low).toShort()
        }
        val scale = 2048.0f
        return ImuPacket(int16Le(0) / scale, int16Le(2) / scale, int16Le(4) / scale)
    }
}
