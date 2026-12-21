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

class LocalHashEmbeddingProvider : EmbeddingProvider {
    override val dimensions: Int = DIMENSIONS

    override suspend fun embed(text: String): FloatArray {
        val tokens = tokenize(text).ifEmpty { listOf("") }
        val vector = FloatArray(DIMENSIONS)
        for (token in tokens) {
            val hash = stableHash(token)
            val index = ((hash ushr 1) % DIMENSIONS.toLong()).toInt()
            val sign = if ((hash and 1L) == 0L) 1f else -1f
            vector[index] += sign
        }
        return normalize(vector)
    }

    private fun tokenize(text: String): List<String> =
        text.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("").split(' ').filter { it.isNotEmpty() }

    private fun stableHash(token: String): Long {
        var h = HASH_OFFSET
        for (ch in token) {
            h = h xor ch.code.toLong()
            h *= HASH_PRIME
        }
        return h
    }

    private fun normalize(vector: FloatArray): FloatArray {
        var sum = 0.0
        for (value in vector) sum += value.toDouble() * value.toDouble()
        if (sum <= 0.0) {
            val fallback = FloatArray(DIMENSIONS)
            fallback[0] = 1f
            return fallback
        }
        val norm = kotlin.math.sqrt(sum).toFloat()
        for (i in vector.indices) vector[i] = vector[i] / norm
        return vector
    }

    companion object {
        private const val DIMENSIONS = 384
        private const val HASH_OFFSET = -3750763034362895579L
        private const val HASH_PRIME = 1099511628211L
    }
}
