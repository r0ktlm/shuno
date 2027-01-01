package app.shuno.voice.data

/**
 * Maps timestamps from old words onto edited paragraph text using Longest Common Subsequence (Section 13).
 * Unchanged words keep their original timestamps; newly inserted words share the time span between neighbours.
 */
object EditTimeMapper {

    fun mapEditedText(
        oldWords: List<StoredWord>,
        newText: String,
        paraStartMs: Long,
        paraEndMs: Long,
        defaultLang: String = "bn",
    ): List<StoredWord> {
        val newTokens = newText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (newTokens.isEmpty()) return emptyList()
        if (oldWords.isEmpty()) {
            val dur = (paraEndMs - paraStartMs).coerceAtLeast(newTokens.size.toLong())
            val step = dur / newTokens.size
            return newTokens.mapIndexed { i, tok ->
                val s = paraStartMs + i * step
                val e = if (i == newTokens.lastIndex) paraEndMs.coerceAtLeast(s + 1) else s + step
                StoredWord(t = tok, s = s, e = e, lang = defaultLang, j = false)
            }
        }

        val m = oldWords.size
        val n = newTokens.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (oldWords[i].t == newTokens[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        // Reconstruct matched old index for each new token index
        val matchOld = IntArray(n) { -1 }
        var i = 0
        var j = 0
        while (i < m && j < n) {
            if (oldWords[i].t == newTokens[j]) {
                matchOld[j] = i
                i++
                j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                i++
            } else {
                j++
            }
        }

        val result = arrayOfNulls<StoredWord>(n)
        for (idx in 0 until n) {
            val oi = matchOld[idx]
            if (oi >= 0) {
                result[idx] = oldWords[oi]
            }
        }

        // Fill unmatched runs by interpolating between neighbouring matched words
        var k = 0
        while (k < n) {
            if (result[k] != null) {
                k++
                continue
            }
            val runStart = k
            while (k < n && result[k] == null) k++
            val runEnd = k // exclusive
            val count = runEnd - runStart

            val leftTime = if (runStart > 0) result[runStart - 1]!!.e else paraStartMs
            val rightTime = if (runEnd < n) result[runEnd]!!.s else paraEndMs
            val span = (rightTime - leftTime).coerceAtLeast(count.toLong())
            val step = span / count
            val lang = if (runStart > 0) result[runStart - 1]!!.lang else defaultLang

            for (offset in 0 until count) {
                val s = leftTime + offset * step
                val e = if (offset == count - 1) rightTime.coerceAtLeast(s + 1) else s + step
                result[runStart + offset] = StoredWord(
                    t = newTokens[runStart + offset],
                    s = s,
                    e = e,
                    lang = lang,
                    j = false,
                )
            }
        }

        return result.filterNotNull()
    }
}
