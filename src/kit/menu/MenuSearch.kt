package adm.kit.menu

import adm.ec.features.EcModuleEditor

/**
 * Shared search matching across both Freshgineer Feature settings and
 * EngineerClient Module settings (including settings inside collapsed dropdowns).
 */
object MenuSearch {
    data class Match(
        val entry: Layout.Entry,
        val nameMatched: Boolean,
        val matchedSettings: List<String>,
    )

    fun match(entry: Layout.Entry, rawQuery: String): Match? {
        val q = rawQuery.trim()
        if (q.isEmpty()) return Match(entry, true, emptyList())
        val nameMatched = entry.name.contains(q, ignoreCase = true)
        val matched = ArrayList<String>()

        val f = entry.feature
        if (f != null) {
            val ecEditor = MenuHost.editors[f.id] as? EcModuleEditor
            if (ecEditor != null) {
                val mod = ecEditor.module
                if (!nameMatched && mod.description.contains(q, ignoreCase = true)) {
                    matched.add(mod.name)
                }
                for (s in mod.settings) {
                    if (s.name.contains(q, ignoreCase = true) || s.description.contains(q, ignoreCase = true)) {
                        matched.add(s.name)
                    }
                }
            } else {
                for (s in f.settings.values) {
                    if (s.label.contains(q, ignoreCase = true) || s.id.contains(q, ignoreCase = true)) {
                        matched.add(s.label)
                    }
                }
            }
        }

        return if (nameMatched || matched.isNotEmpty()) {
            Match(entry, nameMatched, matched)
        } else {
            null
        }
    }

    fun matches(entry: Layout.Entry, query: String): Boolean = match(entry, query) != null

    fun applyFilterToEditor(editor: Menu?, query: String) {
        if (editor is EcModuleEditor) {
            editor.searchFilter = query.trim()
        }
    }
}
