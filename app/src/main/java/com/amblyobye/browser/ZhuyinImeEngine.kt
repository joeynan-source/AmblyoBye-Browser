package com.amblyobye.browser

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Offline Traditional Chinese Zhuyin (Bopomofo) IME engine using standard Daqian rules.
 * Supports slot-based syllable composition (initial + medial + final + tone), live candidate
 * preview before tone selection, both prefix and postfix neutral tone (˙), and associative
 * next-word/phrase suggestions loaded from local assets.
 */
class ZhuyinImeEngine(
    private val syllableMap: Map<String, String>,
    private val assocMap: Map<String, List<String>>
) {

    enum class Slot { INITIAL, MEDIAL, FINAL, TONE }

    data class InputResult(
        val committedText: String = "",
        val handledByIme: Boolean = true
    )

    private var initial: Char? = null
    private var medial: Char? = null
    private var finalVowel: Char? = null
    private var tone: Char? = null
    private val slotOrder: MutableList<Slot> = mutableListOf()

    private val recentContext: StringBuilder = StringBuilder()

    private val baseToTonedKeys: Map<String, List<String>> by lazy {
        val grouped = HashMap<String, MutableList<String>>(syllableMap.size)
        for (key in syllableMap.keys) {
            val base = stripTone(key)
            grouped.getOrPut(base) { mutableListOf() }.add(key)
        }
        val tonePriority = mapOf('\u0000' to 0, 'ˊ' to 1, 'ˇ' to 2, 'ˋ' to 3, '˙' to 4)
        for (list in grouped.values) {
            list.sortBy { key ->
                val last = key.lastOrNull()
                if (last != null && last in TONE_MARKS) tonePriority[last] ?: 5 else 0
            }
        }
        grouped
    }

    companion object {
        private const val TAG = "ZhuyinImeEngine"
        private const val DICT_ASSET = "zhuyin_dict.txt"
        private const val ASSOC_ASSET = "zhuyin_assoc.txt"

        private const val INITIALS = "ㄅㄆㄇㄈㄉㄊㄋㄌㄍㄎㄏㄐㄑㄒㄓㄔㄕㄖㄗㄘㄙ"
        private const val MEDIALS = "ㄧㄨㄩ"
        private const val FINALS = "ㄚㄛㄜㄝㄞㄟㄠㄡㄢㄣㄤㄥㄦ"
        private const val TONE_MARKS = "ˊˇˋ˙"
        private const val FIRST_TONE_MARKER = ' '

        fun isInitial(ch: Char): Boolean = ch in INITIALS
        fun isMedial(ch: Char): Boolean = ch in MEDIALS
        fun isFinal(ch: Char): Boolean = ch in FINALS
        fun isToneMark(ch: Char): Boolean = ch in TONE_MARKS
        fun isZhuyinKey(ch: Char): Boolean =
            isInitial(ch) || isMedial(ch) || isFinal(ch) || isToneMark(ch)

        private fun stripTone(syllable: String): String {
            if (syllable.isEmpty()) return syllable
            val last = syllable.last()
            return if (last in TONE_MARKS) syllable.substring(0, syllable.length - 1) else syllable
        }

        fun loadFromAssets(context: Context): ZhuyinImeEngine {
            val dict = HashMap<String, String>(2048)
            val assoc = HashMap<String, List<String>>(8192)

            try {
                context.assets.open(DICT_ASSET).use { stream ->
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
                        lines.forEach { rawLine ->
                            val line = rawLine.removePrefix("\uFEFF")
                            val tab = line.indexOf('\t')
                            if (tab > 0 && tab < line.length - 1) {
                                dict[line.substring(0, tab)] = line.substring(tab + 1)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load $DICT_ASSET", e)
            }

            try {
                context.assets.open(ASSOC_ASSET).use { stream ->
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
                        lines.forEach { rawLine ->
                            val line = rawLine.removePrefix("\uFEFF")
                            val tab = line.indexOf('\t')
                            if (tab > 0 && tab < line.length - 1) {
                                val prefix = line.substring(0, tab)
                                val items = line.substring(tab + 1)
                                    .split('|')
                                    .filter { it.isNotEmpty() }
                                if (items.isNotEmpty()) {
                                    assoc[prefix] = items
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load $ASSOC_ASSET", e)
            }

            Log.i(TAG, "Loaded Zhuyin dictionary: ${dict.size} syllables, ${assoc.size} assoc prefixes")
            return ZhuyinImeEngine(dict, assoc)
        }
    }

    fun isComposing(): Boolean =
        initial != null || medial != null || finalVowel != null || tone != null

    fun hasPhoneticBase(): Boolean =
        initial != null || medial != null || finalVowel != null

    fun getComposingBase(): String = buildString(3) {
        initial?.let { append(it) }
        medial?.let { append(it) }
        finalVowel?.let { append(it) }
    }

    fun getComposingDisplay(): String = buildString(5) {
        if (tone == '˙' && !hasPhoneticBase()) {
            append('˙')
            return@buildString
        }
        initial?.let { append(it) }
        medial?.let { append(it) }
        finalVowel?.let { append(it) }
        when (val t = tone) {
            FIRST_TONE_MARKER -> append('ˉ')
            null -> {}
            else -> append(t)
        }
    }

    fun clearComposing() {
        initial = null
        medial = null
        finalVowel = null
        tone = null
        slotOrder.clear()
    }

    fun clearAll() {
        clearComposing()
        recentContext.clear()
    }

    fun syncContextFromText(fullText: String) {
        recentContext.clear()
        if (fullText.isNotEmpty()) {
            val tail = if (fullText.length > 4) fullText.substring(fullText.length - 4) else fullText
            recentContext.append(tail)
        }
    }

    private fun recordCommitted(text: String) {
        if (text.isEmpty()) return
        recentContext.append(text)
        if (recentContext.length > 4) {
            recentContext.delete(0, recentContext.length - 4)
        }
    }

    private fun setSlot(slot: Slot, ch: Char) {
        when (slot) {
            Slot.INITIAL -> initial = ch
            Slot.MEDIAL -> medial = ch
            Slot.FINAL -> finalVowel = ch
            Slot.TONE -> tone = ch
        }
        slotOrder.remove(slot)
        slotOrder.add(slot)
    }

    /**
     * Feeds a single Zhuyin symbol or tone mark into the engine.
     * If a complete syllable (with tone) is already composed and a new phonetic symbol arrives,
     * the top candidate is automatically committed and the new symbol starts the next syllable.
     */
    fun inputZhuyinChar(ch: Char): InputResult {
        if (isToneMark(ch)) {
            if (ch == '˙' && !hasPhoneticBase()) {
                // Allow Taiwan prefix neutral-tone input: ˙ + ㄉ + ㄜ -> 的
                setSlot(Slot.TONE, ch)
                return InputResult()
            }
            if (!hasPhoneticBase()) {
                // Tone mark pressed with no phonetic base: ignore safely
                return InputResult()
            }
            setSlot(Slot.TONE, ch)
            return InputResult()
        }

        val slot = when {
            isInitial(ch) -> Slot.INITIAL
            isMedial(ch) -> Slot.MEDIAL
            isFinal(ch) -> Slot.FINAL
            else -> return InputResult(handledByIme = false)
        }

        var autoCommitted = ""
        // If user already finished a syllable with tone, auto-commit the top candidate and start a
        // fresh syllable (while still allowing prefix neutral tone ˙ + initial + medial + final).
        val isPreNeutral = (tone == '˙' && slotOrder.firstOrNull() == Slot.TONE)
        val shouldContinuePreNeutral = if (isPreNeutral) {
            val slotEmpty = when (slot) {
                Slot.INITIAL -> initial == null
                Slot.MEDIAL -> medial == null
                Slot.FINAL -> finalVowel == null
                Slot.TONE -> false
            }
            if (!slotEmpty) {
                false
            } else {
                val candInit = if (slot == Slot.INITIAL) ch else initial
                val candMed = if (slot == Slot.MEDIAL) ch else medial
                val candFin = if (slot == Slot.FINAL) ch else finalVowel
                val nextBase = buildString(3) {
                    candInit?.let { append(it) }
                    candMed?.let { append(it) }
                    candFin?.let { append(it) }
                }
                // Continue building pre-neutral syllable if current has no match yet or next forms a match
                getCandidates().isEmpty() || syllableMap.containsKey("${nextBase}˙")
            }
        } else {
            false
        }

        if (hasPhoneticBase() && tone != null && !shouldContinuePreNeutral) {
            val top = getCandidates().firstOrNull()
            if (top != null) {
                autoCommitted = top
                recordCommitted(top)
            }
            clearComposing()
        }

        setSlot(slot, ch)
        return InputResult(committedText = autoCommitted, handledByIme = true)
    }

    /**
     * Handles Space (一聲 / 空格):
     * - If not composing: commits a literal space.
     * - If composing without tone and 1st-tone matches exist: locks 1st tone.
     * - Otherwise: commits the top candidate (if any) and clears composing.
     */
    fun inputSpace(): InputResult {
        if (!isComposing()) {
            recentContext.clear()
            return InputResult(committedText = " ", handledByIme = true)
        }

        val base = getComposingBase()
        if (base.isEmpty()) {
            clearComposing()
            recentContext.clear()
            return InputResult(committedText = " ", handledByIme = true)
        }

        if (tone == null && syllableMap.containsKey(base)) {
            setSlot(Slot.TONE, FIRST_TONE_MARKER)
            return InputResult(handledByIme = true)
        }

        val top = getCandidates().firstOrNull()
        clearComposing()
        return if (top != null) {
            recordCommitted(top)
            InputResult(committedText = top, handledByIme = true)
        } else {
            InputResult(handledByIme = true)
        }
    }

    /**
     * Handles Backspace:
     * - If composing: removes the most recently entered Zhuyin slot and consumes the key.
     * - If not composing: trims recent association context and returns handledByIme = false
     *   so the caller deletes one character from the active text field.
     */
    fun inputBackspace(): InputResult {
        if (isComposing()) {
            val lastSlot = if (slotOrder.isNotEmpty()) {
                slotOrder.removeAt(slotOrder.size - 1)
            } else {
                when {
                    tone != null -> Slot.TONE
                    finalVowel != null -> Slot.FINAL
                    medial != null -> Slot.MEDIAL
                    else -> Slot.INITIAL
                }
            }
            when (lastSlot) {
                Slot.INITIAL -> initial = null
                Slot.MEDIAL -> medial = null
                Slot.FINAL -> finalVowel = null
                Slot.TONE -> tone = null
            }
            return InputResult(handledByIme = true)
        }

        if (recentContext.isNotEmpty()) {
            recentContext.deleteCharAt(recentContext.length - 1)
        }
        return InputResult(handledByIme = false)
    }

    /**
     * Commits a candidate tapped by the user (either a Zhuyin character candidate or an
     * associative follow-up suggestion).
     */
    fun selectCandidate(candidate: String): InputResult {
        if (candidate.isEmpty()) return InputResult()
        if (isComposing()) {
            clearComposing()
        }
        recordCommitted(candidate)
        return InputResult(committedText = candidate, handledByIme = true)
    }

    /**
     * Flushes any pending composing syllable by committing its top candidate (used before
     * submitting search or inserting punctuation).
     */
    fun flushTopCandidate(): String {
        if (!isComposing()) return ""
        val top = getCandidates().firstOrNull() ?: ""
        clearComposing()
        if (top.isNotEmpty()) {
            recordCommitted(top)
        }
        return top
    }

    /**
     * Returns true if the current candidate list is associative phrase suggestions rather than
     * active Zhuyin syllable matches.
     */
    fun isShowingAssociations(): Boolean = !isComposing() && getAssociationCandidates().isNotEmpty()

    /**
     * Returns the current list of candidates:
     * - While composing: exact tone matches if tone is set; otherwise live matches across tones
     *   (1st tone prioritized first).
     * - When idle: associative follow-up phrases for recently committed Chinese characters.
     */
    fun getCandidates(): List<String> {
        if (!isComposing()) {
            return getAssociationCandidates()
        }

        val base = getComposingBase()
        if (base.isEmpty()) return emptyList()

        val activeTone = tone
        if (activeTone != null) {
            val lookupKey = if (activeTone == FIRST_TONE_MARKER) base else "$base$activeTone"
            val chars = syllableMap[lookupKey] ?: return emptyList()
            val result = ArrayList<String>(chars.length)
            var idx = 0
            while (idx < chars.length) {
                val cp = chars.codePointAt(idx)
                result.add(String(Character.toChars(cp)))
                idx += Character.charCount(cp)
            }
            return result
        }

        // Live preview before tone selection: prioritize 1st tone, then top chars from other tones
        val tonedKeys = baseToTonedKeys[base] ?: return emptyList()
        val seen = LinkedHashSet<String>(48)
        for (key in tonedKeys) {
            val chars = syllableMap[key] ?: continue
            val limit = if (key == base) 16 else 8
            var added = 0
            var idx = 0
            while (idx < chars.length && added < limit) {
                val cp = chars.codePointAt(idx)
                seen.add(String(Character.toChars(cp)))
                idx += Character.charCount(cp)
                added++
                if (seen.size >= 48) return seen.toList()
            }
        }
        return seen.toList()
    }

    private fun getAssociationCandidates(): List<String> {
        if (recentContext.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>(16)
        if (recentContext.length >= 2) {
            val p2 = recentContext.substring(recentContext.length - 2)
            assocMap[p2]?.forEach {
                if (seen.size < 16) seen.add(it)
            }
        }
        val p1 = recentContext.substring(recentContext.length - 1)
        assocMap[p1]?.forEach {
            if (seen.size < 16) seen.add(it)
        }
        return seen.toList()
    }
}
