package android.media

/** Test-only AudioManager that keeps stream volume in memory (android.jar methods are stubs). */
class FakeAudioManager : AudioManager() {
    var maxVolume: Int = 15
    var currentVolume: Int = 0
    val setCalls = mutableListOf<Triple<Int, Int, Int>>()

    override fun getStreamMaxVolume(streamType: Int): Int = maxVolume
    override fun getStreamVolume(streamType: Int): Int = currentVolume
    override fun setStreamVolume(streamType: Int, index: Int, flags: Int) {
        setCalls += Triple(streamType, index, flags)
        currentVolume = index
    }
}
