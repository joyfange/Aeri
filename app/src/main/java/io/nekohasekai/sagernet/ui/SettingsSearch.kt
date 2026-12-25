/******************************************************************************
 *                                                                            *
 * Copyright (C) 2026  Exclave contributors                                   *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify      *
 * it under the terms of the GNU General Public License as published by      *
 * the Free Software Foundation, either version 3 of the License, or         *
 *  (at your option) any later version.                                       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.XmlResourceParser
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutSettingsSearchBinding
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.widget.MaterialAlertDialogBuilder
import org.xmlpull.v1.XmlPullParser

/**
 * round 53: 搜索设置. The rows of the settings page (as they are shown, so with their current
 * summaries) and of the appearance sub pages it hosts (read from their XML), matched by title and
 * summary; picking one opens its page and scrolls to it (see SettingsFragment.openSearchResult).
 */
object SettingsSearch {

    /** [page] is null for the settings page itself (then [preference] is the live row) */
    class Entry(
        val page: String?,
        val key: String?,
        val title: String,
        val summary: String,
        val section: String,
        val preference: Preference?,
    ) {
        fun matches(query: String) =
            title.contains(query, ignoreCase = true) || summary.contains(query, ignoreCase = true)
    }

    private const val NS_APP = "http://schemas.android.com/apk/res-auto"
    private const val NS_ANDROID = "http://schemas.android.com/apk/res/android"

    /** the appearance sub pages SettingsFragment.openPage opens as preference pages */
    private val SUB_PAGES = listOf(
        Key.UI_PAGE_CUSTOMIZATION to R.xml.appearance_customization_preferences,
        Key.UI_PAGE_SCALE to R.xml.appearance_scale_preferences,
    )

    fun collect(context: Context, screen: PreferenceGroup): List<Entry> {
        val entries = mutableListOf<Entry>()
        walk(screen, context.getString(R.string.settings), entries)
        for ((page, xml) in SUB_PAGES) {
            try {
                readXml(context, xml, page, context.getString(AppearanceSettingsFragment.titleRes(page)), entries)
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
        return entries
    }

    private fun walk(group: PreferenceGroup, section: String, out: MutableList<Entry>) {
        for (i in 0 until group.preferenceCount) {
            val preference = group.getPreference(i)
            if (!preference.isVisible) continue
            if (preference is PreferenceGroup) {
                walk(preference, preference.title?.toString() ?: section, out)
                if (preference is PreferenceCategory) continue
            }
            val title = preference.title?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val summary = try {
                preference.summary?.toString() ?: ""
            } catch (_: Exception) {
                "" // a summary provider that is not ready yet
            }
            out.add(Entry(null, preference.key, title, summary, section, preference))
        }
    }

    private fun readXml(context: Context, xml: Int, page: String, pageTitle: String, out: MutableList<Entry>) {
        val parser = context.resources.getXml(xml)
        try {
            var section = pageTitle
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                val title = parser.text(context, "title") ?: continue
                if (parser.name.endsWith("PreferenceCategory")) {
                    section = "$pageTitle › $title"
                    continue
                }
                val key = parser.text(context, "key") ?: continue
                out.add(Entry(page, key, title, parser.text(context, "summary") ?: "", section, null))
            }
        } finally {
            parser.close()
        }
    }

    /** an attribute of either namespace, a string resource resolved */
    private fun XmlResourceParser.text(context: Context, name: String): String? {
        for (ns in arrayOf(NS_APP, NS_ANDROID)) {
            val res = getAttributeResourceValue(ns, name, 0)
            if (res != 0) return try {
                context.getString(res)
            } catch (_: Exception) {
                null
            }
            getAttributeValue(ns, name)?.takeIf { it.isNotBlank() && !it.startsWith("@") }?.let { return it }
        }
        return null
    }

    /** the search dialog; [onPick] gets the chosen row */
    fun show(context: Context, entries: List<Entry>, onPick: (Entry) -> Unit) {
        val binding = LayoutSettingsSearchBinding.inflate(LayoutInflater.from(context))
        val shown = ArrayList(entries)
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(parent.context)
                    .inflate(android.R.layout.simple_list_item_2, parent, false)
                val entry = shown[position]
                view.findViewById<TextView>(android.R.id.text1).text = entry.title
                view.findViewById<TextView>(android.R.id.text2).text =
                    if (entry.summary.isBlank()) entry.section else entry.section + " · " + entry.summary
                return view
            }
        }
        binding.searchResults.adapter = adapter
        binding.searchInput.doAfterTextChanged { text ->
            val query = text?.toString()?.trim() ?: ""
            shown.clear()
            shown.addAll(if (query.isEmpty()) entries else entries.filter { it.matches(query) })
            adapter.notifyDataSetChanged()
            binding.searchEmpty.isVisible = shown.isEmpty()
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.settings_search)
            .setView(binding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        binding.searchResults.setOnItemClickListener { _, _, position, _ ->
            val entry = shown.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            onPick(entry)
        }
        binding.searchInput.requestFocus()
    }

}
