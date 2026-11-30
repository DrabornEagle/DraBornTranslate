// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate.liveaudio

internal object DialoguePrompt {
    private val spacing = Regex("\\s+")
    private val format = Regex("^\\s*(?:translation|translated text|çeviri|türkçe|subtitle)\\s*:",
        RegexOption.IGNORE_CASE)
    private val contextKeys = Regex(
        """\b(?:it|that|the other|the same|this one|that one|their|these|those|down|strapped|heat|hot|clean|good|out of|killing me|back)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val meta = Regex("""(?i)\[/?(?:source text|background information)]|(?:^|\n)\s*(?:en|tr|english):""")
    private val special = Regex("""<\|[^<>]{1,40}\|>""")

    fun background(source: String, recent: List<String>): String? =
        if (contextKeys.containsMatchIn(source) || source.count { it == ' ' } <= 3) {
            recent.takeLast(2).joinToString(" ") { it.trim() }.takeLast(310).takeIf(String::isNotBlank)
        } else null

    fun content(source: String, background: String?): String {
        val current = source.replace(special, "")
        if (background.isNullOrBlank()) {
            return "Translate the following text into Turkish. Note that you should only output the translated result without any additional explanation:\n\n$current"
        }
        return "[Background Information]\n" + background.replace(special, "") +
            "\n\nPlease translate the following text into Turkish, taking the provided background information into consideration." +
            "\n\n[Source Text]\n$current"
    }

    fun subtitle(response: String, source: String, background: String?): String? {
        if (response.trimStart().startsWith('[') || meta.containsMatchIn(response) || '<' in response || response.contains('\uFFFD')) return null
        val line = response.trim().replaceFirst(format, "").trim().trim('"', '“', '”').replace(spacing, " ")
        val current = LiveLanguage.key(line)
        val recent = background?.let(LiveLanguage::key)
        if (current.isEmpty() || line.length > 280 || line.length > source.length * 3 + 24 ||
            (recent != null && current.length >= 12 && current in recent)) return null
        return line
    }
}
