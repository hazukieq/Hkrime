package com.hazukieq.hkrime.settings.fragments

import android.os.Bundle
import android.view.Menu
import android.view.View
import androidx.core.view.forEach
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.settings.components.SchemaPickerDialog
import com.hazukieq.hkrime.settings.tunePreferenceList
import timber.log.Timber

/**
 * 二级页「输入方案」：按已启用 / 未启用分组展示全部已安装方案；
 * 点击任意方案进入三级页 [SchemaDetailFragment] 查看方案设计信息、使用说明、切换布局或启停。
 */
class SchemasFragment : PreferenceFragmentCompat() {
    private var lastFingerprint: String = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        setHasOptionsMenu(true)
        rebuildListIfNeeded(force = true)
    }

    override fun onResume() {
        super.onResume()
        activity?.title = getString(R.string.pref_schemas)
        // 仅在方案启停/切换/布局实际变化时刷新，避免页面跳转返回时闪烁重绘。
        rebuildListIfNeeded(force = false)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    private fun rebuildListIfNeeded(force: Boolean) {
        val ctx = context ?: return
        val screen = preferenceScreen ?: return

        runCatching { Hkrime.get(ctx, false) }
        val available = runCatching { Hkrime.get_available_schema_list() }.getOrElse {
            Timber.w(it, "SchemasFragment: get_available_schema_list failed")
            emptyList()
        }.sortedBy { it["schema_id"].orEmpty() }

        val selectedIds = runCatching {
            Hkrime.get_selected_schema_list().mapNotNull { it["schema_id"] }.toSet()
        }.getOrDefault(emptySet())
        val activeId = runCatching { Hkrime.getSchemaId().orEmpty() }.getOrDefault("")

        val looks = AppPrefs.defaultInstance().looks
        val fp = buildString {
            append(activeId).append('|')
            append(selectedIds.sorted().joinToString(",")).append('|')
            for (m in available) {
                val id = m["schema_id"].orEmpty()
                append(id).append('=').append(looks.selectedKeyboardLayout(id)).append(';')
            }
        }
        if (!force && fp == lastFingerprint && screen.preferenceCount > 0) {
            return
        }
        lastFingerprint = fp
        screen.removeAll()

        val config = runCatching { Config.get(ctx).also { it.reset() } }.getOrNull()

        if (available.isEmpty()) {
            screen.addPreference(Preference(ctx).apply {
                isIconSpaceReserved = false
                isSelectable = false
                title = getString(R.string.no_schemas)
            })
            return
        }

        val enabledList = available.filter { it["schema_id"] in selectedIds }
            .sortedByDescending { it["schema_id"] == activeId }
        val disabledList = available.filter { it["schema_id"] !in selectedIds }

        if (enabledList.isNotEmpty()) {
            val cat = PreferenceCategory(ctx).apply {
                isIconSpaceReserved = false
                title = "已启用方案"
            }
            screen.addPreference(cat)
            for (m in enabledList) {
                cat.addPreference(buildSchemaItem(ctx, config, m, enabled = true, isActive = m["schema_id"] == activeId))
            }
        }

        if (disabledList.isNotEmpty()) {
            val cat = PreferenceCategory(ctx).apply {
                isIconSpaceReserved = false
                title = "未启用方案"
            }
            screen.addPreference(cat)
            for (m in disabledList) {
                cat.addPreference(buildSchemaItem(ctx, config, m, enabled = false, isActive = false))
            }
        }

        val manageCat = PreferenceCategory(ctx).apply {
            isIconSpaceReserved = false
            title = "方案管理"
        }
        screen.addPreference(manageCat)
        manageCat.addPreference(Preference(ctx).apply {
            key = "schemas__batch_manage"
            isIconSpaceReserved = false
            title = "批量启用 / 停用方案"
            summary = "勾选需要启用的方案并部署"
            setOnPreferenceClickListener {
                SchemaPickerDialog(ctx).apply {
                    onDismiss = { rebuildListIfNeeded(force = false) }
                }.show()
                true
            }
        })
    }

    private fun buildSchemaItem(
        ctx: android.content.Context,
        config: Config?,
        schemaMap: Map<String?, String?>,
        enabled: Boolean,
        isActive: Boolean,
    ): Preference {
        val schemaId = schemaMap["schema_id"].orEmpty()
        val schemaName = schemaMap["name"].orEmpty().ifEmpty { schemaId }
        val kbType = runCatching { Hkrime.getSchemaKeyboardType(schemaId) }.getOrDefault("qwerty")
        val kbTypeLabel = formatKeyboardType(kbType)
        val layoutSummary = runCatching {
            val overrideId = AppPrefs.defaultInstance().looks.selectedKeyboardLayout(schemaId)
            if (overrideId.isEmpty()) {
                "布局：跟随主题"
            } else {
                val name = config?.getAvailableLayoutsForSchema(schemaId)
                    ?.firstOrNull { it.id == overrideId }?.name ?: overrideId
                "布局：$name"
            }
        }.getOrDefault("")

        val parts = ArrayList<String>(3)
        if (isActive) parts.add("当前使用")
        parts.add(kbTypeLabel)
        if (layoutSummary.isNotEmpty()) parts.add(layoutSummary)

        return Preference(ctx).apply {
            key = "schema_item__$schemaId"
            isIconSpaceReserved = false
            title = schemaName
            summary = parts.joinToString(" · ")
            fragment = SchemaDetailFragment::class.java.name
            extras.putString(SchemaDetailFragment.ARG_SCHEMA_ID, schemaId)
            extras.putString(SchemaDetailFragment.ARG_SCHEMA_NAME, schemaName)
            extras.putBoolean(SchemaDetailFragment.ARG_ENABLED, enabled)
        }
    }

    companion object {
        internal fun formatKeyboardType(type: String): String = when (type.lowercase()) {
            "12key" -> "12 键音码"
            "9key" -> "9 键音码"
            "qwerty" -> "26 键全键盘"
            "wubi" -> "五笔键盘"
            "stroke" -> "笔画键盘"
            "bopomofo" -> "注音键盘"
            "physic", "physical" -> "外设物理键盘"
            else -> type
        }
    }
}
