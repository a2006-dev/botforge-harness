package com.botforge.memory

object RrfFusion {
    fun fuse(lists: List<List<String>>, k: Int = 60): Map<String, Double> {
        val scores = LinkedHashMap<String, Double>()
        for (list in lists) {
            var rank = 0
            for (id in list) {
                rank++
                val increment = 1.0 / (k.toDouble() + rank)
                scores[id] = (scores[id] ?: 0.0) + increment
            }
        }
        return scores
    }

    fun ranked(lists: List<List<String>>, k: Int = 60): List<String> =
        fuse(lists, k).entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .map { it.key }
}
