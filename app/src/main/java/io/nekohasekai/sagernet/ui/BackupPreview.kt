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
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.WebDavBackup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.preference.PublicDatabase

/**
 * round 53: restore preview. The counts of a backup file ([of]) or of this device ([current]),
 * shown before [BackupFragment.finishImport] overwrites anything.
 */
class BackupPreview(
    val groups: Int,
    val profiles: Int,
    val rules: Int,
    val assets: Int,
    val settings: Int,
    val skins: Int,
    val images: Int,
    private val hasProfiles: Boolean,
    private val hasRules: Boolean,
    private val hasSettings: Boolean,
) {

    companion object {

        private fun JsonObject.count(key: String): Int {
            val element = get(key) ?: return 0
            return when {
                element.isJsonArray -> element.asJsonArray.size()
                element.isJsonObject -> element.asJsonObject.size()
                else -> 0
            }
        }

        fun of(content: JsonObject) = BackupPreview(
            groups = content.count("groups"),
            profiles = content.count("profiles"),
            rules = content.count("rules"),
            assets = content.count("assets"),
            settings = content.count("settings"),
            skins = content.count("skins"),
            images = content.count("skin_images"),
            hasProfiles = content.has("profiles"),
            hasRules = content.has("rules"),
            hasSettings = content.has("settings"),
        )

        /** blocking: reads the databases */
        fun current(): BackupPreview {
            val groups = SagerDatabase.groupDao.allGroups()
            return BackupPreview(
                groups = groups.size,
                profiles = groups.sumOf { SagerDatabase.proxyDao.countByGroup(it.id) }.toInt(),
                rules = SagerDatabase.rulesDao.allRules().size,
                assets = SagerDatabase.assetDao.getAll().size,
                settings = PublicDatabase.kvPairDao.all().count { it.key !in WebDavBackup.KEYS },
                skins = 0,
                images = 0,
                hasProfiles = true,
                hasRules = true,
                hasSettings = true,
            )
        }
    }

    /** what the file holds, one line per part */
    fun describe(context: Context): String {
        val lines = mutableListOf(context.getString(R.string.backup_preview_contains))
        if (hasProfiles) lines.add("• " + context.getString(R.string.backup_preview_profiles, groups, profiles))
        if (hasRules) lines.add("• " + context.getString(R.string.backup_preview_rules, rules, assets))
        if (hasSettings) {
            lines.add("• " + context.getString(R.string.backup_preview_settings, settings))
            if (skins > 0 || images > 0) {
                lines.add("• " + context.getString(R.string.backup_preview_images, skins, images))
            }
        }
        return lines.joinToString("\n")
    }

    /**
     * What importing the checked parts replaces on this device (this is [current]), or null
     * when nothing is checked.
     */
    fun overwriteWarning(context: Context, profile: Boolean, rule: Boolean, setting: Boolean): String? {
        val lines = mutableListOf<String>()
        if (profile) lines.add("• " + context.getString(R.string.backup_overwrite_profiles, groups, profiles))
        if (rule) lines.add("• " + context.getString(R.string.backup_overwrite_rules, rules, assets))
        if (setting) {
            lines.add("• " + context.getString(R.string.backup_overwrite_settings, settings))
            lines.add("• " + context.getString(R.string.backup_overwrite_skins))
        }
        if (lines.isEmpty()) return null
        return (listOf(context.getString(R.string.backup_overwrite_title)) + lines).joinToString("\n")
    }

}
