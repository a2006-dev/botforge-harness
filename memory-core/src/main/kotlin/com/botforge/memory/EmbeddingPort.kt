package com.botforge.memory

interface EmbeddingProvider {
    val dimensions: Int
    suspend fun embed(text: String): FloatArray?
}

object CosineSimilarity {
    fun of(a: FloatArray, b: FloatArray): Double {
        val n = minOf(a.size, b.size)
        if (n <= 0) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 0 until n) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            dot += x * y
            normA += x * x
            normB += y * y
        }
        if (normA <= 0.0 || normB <= 0.0) return 0.0
        val sim = dot / (kotlin.math.sqrt(normA) * kotlin.math.sqrt(normB))
        return sim.coerceIn(-1.0, 1.0)
    }
}
