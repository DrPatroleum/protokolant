package pl.drpatroleum.protokolant.data

/** Fragment transkrypcji z czasem względem początku nagrania. */
data class Segment(val startMs: Long, val endMs: Long, val text: String)
