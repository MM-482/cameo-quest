package dev.pov.tv

import android.content.Context
import java.text.Normalizer
import java.util.Locale

internal data class CameoTvJumpEntry(val key: String, val title: String, val year: String = "")
internal data class CameoTvJumpGroup(val label: String, val key: String, val count: Int)
internal data class CameoTvJumpSection(val label: String, val groups: List<CameoTvJumpGroup>)

/** Indexes the supplied order only. It never invents positions in an unloaded remote catalog. */
internal object CameoTvJumpIndex {
    fun sections(entries: List<CameoTvJumpEntry>): List<CameoTvJumpSection> {
        val known = entries.filter { it.key.isNotBlank() }.distinctBy { it.key }
        fun first(value: String): String {
            val initial = Normalizer.normalize(value.trim(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").uppercase(Locale.ROOT).firstOrNull()
            return initial?.takeIf { it in 'A'..'Z' }?.toString() ?: "#"
        }
        fun groups(values: Map<String, List<CameoTvJumpEntry>>, keys: List<String>) = keys.map { key ->
            val items = values.getValue(key)
            CameoTvJumpGroup(key, items.first().key, items.size)
        }
        val initials = known.groupBy { first(it.title) }
        val years = known.mapNotNull { entry -> Regex("\\b(?:18|19|20|21)[0-9]{2}\\b").find(entry.year)?.value?.let { it to entry } }
        val byYear = years.groupBy({ it.first }, { it.second })
        val byDecade = years.groupBy({ "${it.first.toInt() / 10 * 10}s" }, { it.second })
        return buildList {
            if (initials.isNotEmpty()) add(CameoTvJumpSection("Title initials · A–Z", groups(initials, initials.keys.sortedWith(compareBy<String> { it == "#" }.thenBy { it }))))
            if (byYear.isNotEmpty()) add(CameoTvJumpSection("Release year", groups(byYear, byYear.keys.sortedDescending())))
            if (byDecade.isNotEmpty()) add(CameoTvJumpSection("Decade", groups(byDecade, byDecade.keys.sortedDescending())))
        }
    }
}

internal object CameoTvJumpTo {
    fun show(context: Context, theme: ThemeSpec, title: String, entries: List<CameoTvJumpEntry>, loadedOnly: Boolean, select: (String) -> Unit) {
        val sections = CameoTvJumpIndex.sections(entries)
        if (sections.isEmpty()) return
        val detail = if (loadedOnly) "Jump within the ${entries.size} loaded titles. More titles may be available as you browse."
            else "Jump to the first matching title in this collection."
        CameoPanels.builder(context, theme).setTitle(title).setMessage(detail)
            .setItems(sections.map { it.label }.toTypedArray()) { _, section ->
                val choices = sections[section]
                CameoPanels.builder(context, theme).setTitle(choices.label)
                    .setItems(choices.groups.map { "${it.label} · ${it.count}" }.toTypedArray()) { _, index -> select(choices.groups[index].key) }
                    .setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }
}
