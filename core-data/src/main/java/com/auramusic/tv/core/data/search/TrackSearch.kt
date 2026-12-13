package com.auramusic.tv.core.data.search

import com.auramusic.tv.core.audio.model.AudioTrack

/** Preserve library order and stop as soon as the TV result window is full. */
fun searchLibrary(tracks: List<AudioTrack>, query: String, checkActive: () -> Unit = {}): List<AudioTrack> {
    val q = query.trim()
    if (q.isEmpty()) return tracks.take(40)
    val matcher = PinyinInitials.Query(q)
    val results = ArrayList<AudioTrack>(60)
    for ((index, track) in tracks.withIndex()) {
        if (index % 128 == 0) checkActive()
        if (matcher.matches(track)) {
            results.add(track)
            if (results.size == 60) break
        }
    }
    return results
}
