package com.hazukieq.hkrime.core

import android.os.Handler
import android.os.Looper
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.core.multikey.PhonologySpec
import com.hazukieq.hkrime.core.panel.NeuralLmReranker
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.KeyboardLayoutResolver
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.util.SchemaSpecValidator
import timber.log.Timber

/**
 * librime 生命週期編排：啟動維護、後台維護線程收尾、方案合規校驗、全局開關同步與通知事件分發。
 * 從 [Rime] 抽離，讓 [Rime] 專注於 JNI 契約與線程安全會話操作。
 */
internal object RimeLifecycle {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun clearMainCallbacks() {
        mainHandler.removeCallbacksAndMessages(null)
    }

    fun notifyRejectedSchema(message: String) {
        mainHandler.post { ToastUtils.showLong(message) }
    }

    fun initSchema() {
        val schemaList = Rime.get_schema_list()
        Rime.setSchemaList(schemaList)
        var schemaId = Rime.getSchemaId()
        if (schemaId != ".default") {
            val validation = SchemaSpecValidator.logAndCheckLoaded(schemaId)
            if (!validation.valid) {
                notifyRejectedSchema(validation.formatMessage())
                var fallbackId: String? = null
                if (schemaList != null) {
                    for (o in schemaList) {
                        val m = o as? Map<*, *> ?: continue
                        val candidate = m["schema_id"]?.toString().orEmpty()
                        if (candidate.isNotEmpty() &&
                            candidate != schemaId &&
                            SchemaSpecValidator.logAndCheckLoaded(candidate).valid
                        ) {
                            fallbackId = candidate
                            break
                        }
                    }
                }
                if (fallbackId != null && Rime.select_schema(fallbackId)) {
                    schemaId = Rime.getSchemaId()
                } else {
                    Timber.e("initSchema: no compliant schema available, refusing legacy %s", schemaId)
                    schemaId = ".default"
                }
            }
        }
        Timber.d("initSchema() RimeSchema")
        Rime.setActiveSchema(Rime.RimeSchema(schemaId))
        if (schemaId.isNotEmpty() && schemaId != ".default") {
            try {
                val general = AppPrefs.defaultInstance().general
                if (schemaId != general.lastActiveSchemaId) {
                    general.lastActiveSchemaId = schemaId
                }
                val kbType = RimeSchemaMeta.getSchemaKeyboardType(schemaId)
                if (kbType != general.lastActiveKeyboardType) {
                    general.lastActiveKeyboardType = kbType
                }
                val compatTypes = RimeSchemaMeta.getSchemaCompatibleKeyboardTypes(schemaId)
                val hwSupported = KeyboardLayoutResolver.supportsPhysicalKeyboard(compatTypes)
                if (hwSupported != general.lastActiveHardwareSupported) {
                    general.lastActiveHardwareSupported = hwSupported
                }
            } catch (_: Throwable) {
            }
        }
        if (!Rime.isHardwareModeActive()) {
            TwelveKeyPreedit.updatePhonology(PhonologySpec.fromJson(Rime.get_phonology_spec()))
        }
        if (Rime.isOnMessage()) {
            // 正在 librime Service::Notify 回調內（持有非遞歸 Service::mutex_）：
            // 同步調用 set_option 會再次觸發 Service::Notify 造成主線程自死鎖，延後到主線程下一幀執行。
            // Switch the Kotlin context immediately, before the deferred native options.
            activateNeuralSchema(RimeSchemaMeta.sentenceSchema(schemaId))
            mainHandler.post { Rime.syncGlobalSwitches() }
        } else {
            syncGlobalSwitchesLocked(schemaId)
        }
        Timber.d("initSchema() getStatus")
        Rime.refreshStatus()
        Timber.d("initSchema() done")
    }

    private fun setOptionIfChanged(name: String, want: Boolean) {
        if (Rime.get_option(name) != want) {
            Rime.set_option(name, want)
        }
    }

    private fun activateNeuralSchema(schema: SentenceSchema?): Boolean {
        val mandarin = schema != null && schema.supportsMandarin &&
            AppPrefs.defaultInstance().keyboard.isSchemaNeuralMandarinEnabled(schema.id)
        NeuralLmReranker.activateSchema(schema, mandarin)
        return mandarin
    }

    fun syncGlobalSwitchesLocked(schemaId: String?) {
        try {
            val schema = RimeSchemaMeta.sentenceSchema(schemaId)
            val mandarin = activateNeuralSchema(schema)
            val kb = AppPrefs.defaultInstance().keyboard
            val wantTrad = kb.globalTraditionalOutput
            val scriptObj = if (!schemaId.isNullOrEmpty() && schemaId != ".default") {
                RimeSchemaMeta.getSchemaValueCached(schemaId, "lexicon/script")
            } else {
                null
            }
            val dictScript = scriptObj?.toString()?.trim() ?: "hans"
            val dictIsHant = dictScript.equals("hant", ignoreCase = true)
            val needScriptConvert = (wantTrad && !dictIsHant) || (!wantTrad && dictIsHant)
            setOptionIfChanged("global_script_convert", needScriptConvert)
            setOptionIfChanged("global_emoji", kb.globalEmojiEnabled)
            setOptionIfChanged("global_ywz", kb.globalYwzEnabled)
            setOptionIfChanged("global_custom_phrase", kb.globalCustomPhraseEnabled)
            setOptionIfChanged("hkrime_grammar_off", schema == null || !kb.isSchemaGrammarEnabled(schemaId))
            setOptionIfChanged("hkrime_neural_mandarin", mandarin)
            setOptionIfChanged("onct_fuzzy_m_n", kb.onctFuzzyMN)
            setOptionIfChanged("onct_fuzzy_p_t", kb.onctFuzzyPT)
            setOptionIfChanged("onct_fuzzy_n_ng", kb.onctFuzzyNNg)
            setOptionIfChanged("onct_corrections", kb.onctCorrections)
            val wantRules = kb.onctCustomRules
            val curRules = Rime.get_property("onct_custom_rules").orEmpty()
            if (wantRules != curRules) {
                Rime.set_property("onct_custom_rules", wantRules)
            }
        } catch (t: Throwable) {
            Timber.w(t, "syncGlobalSwitchesLocked skipped")
        }
    }

    fun checkMaintenance(fullCheck: Boolean) {
        val t0 = System.nanoTime()
        val started = Rime.start_maintenance(fullCheck)
        val t1 = System.nanoTime()
        val maint = Rime.is_maintenance_mode()
        Timber.i(
            "Rime.check(%b): start_maintenance=%b(%dms) maintenance_mode=%b",
            fullCheck,
            started,
            (t1 - t0) / 1_000_000,
            maint,
        )
        if (started && maint) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                Rime.setMaintenancePending(true)
                Timber.w("Rime.check: maintenance pending -> run in background, UI keeps responsive")
                val worker = Thread({ runMaintenanceInBackground() }, "rime-maintenance")
                worker.isDaemon = true
                worker.start()
                return
            }
            Rime.join_maintenance_thread()
            Timber.i("Rime.check: joined maintenance in %dms", (System.nanoTime() - t1) / 1_000_000)
        }
    }

    private fun runMaintenanceInBackground() {
        val t0 = System.nanoTime()
        try {
            Rime.join_maintenance_thread()
            Timber.i("Rime: background maintenance finished in %dms", (System.nanoTime() - t0) / 1_000_000)
        } catch (e: Throwable) {
            Timber.e(e, "Rime: background maintenance failed")
        }
        mainHandler.post {
            synchronized(Rime.ENGINE_LOCK) {
                try {
                    if (!Rime.isSelfActive()) return@post
                    if (!Rime.find_session() && Rime.create_session() == 0) {
                        Timber.wtf("Rime: create session failed after maintenance")
                        return@post
                    }
                    // 必須先清除 maintenancePending 再調用 initSchema()，否則 getSchemaId() 會誤返 ".default"
                    Rime.setMaintenancePending(false)
                    initSchema()
                    Rime.setKeyboardRebindPending(true)
                    Timber.i("Rime: re-initialized after background maintenance (schema=%s)", Rime.getSchemaId())
                } catch (e: Throwable) {
                    Timber.e(e, "Rime: re-init after maintenance failed")
                    return@post
                }
            }
            rebindKeyboardWhenServiceReady(0)
        }
    }

    private fun rebindKeyboardWhenServiceReady(attempt: Int) {
        if (attempt > 40) {
            Timber.w("Rime: give up rebinding keyboard (service not ready)")
            return
        }
        val trime = Trime.getServiceOrNull()
        if (trime != null && trime.isInputViewReady) {
            try {
                trime.initKeyboard()
            } catch (e: Throwable) {
                Timber.w(e, "Rime: rebind keyboard failed")
            }
            Rime.setKeyboardRebindPending(false)
            Timber.i("Rime: keyboard rebound after background maintenance (attempt=%d)", attempt)
            return
        }
        mainHandler.postDelayed({ rebindKeyboardWhenServiceReady(attempt + 1) }, 150)
    }

    fun dispatchNotification(messageType: String?, messageValue: String?) {
        val event = RimeEvent.create(messageType.orEmpty(), messageValue.orEmpty())
        if (event !is RimeEvent.UnknownEvent) {
            Timber.i("Notification: %s", event)
        }
        val trime = Trime.getServiceOrNull()
        if (event is RimeEvent.SchemaEvent) {
            if (messageValue == "nill" || (messageValue != null && messageValue.startsWith("nill/"))) {
                return // applyHardwarePageSize 臨時重載佔位，忽略無意義的 UI 重建
            }
            initSchema()
            if (trime != null) {
                mainHandler.post {
                    try {
                        trime.initKeyboard()
                    } catch (t: Throwable) {
                        Timber.w(t, "Notification: initKeyboard failed")
                    }
                }
            }
            Timber.i("Notification: solve SchemaEvent")
        } else if (event is RimeEvent.OptionEvent) {
            Rime.refreshStatus()
            Rime.getContexts() // 切換中英文、簡繁體時更新候選
            if (trime != null && messageValue != null) {
                val value = !messageValue.startsWith("!")
                val option = messageValue.substring(if (value) 0 else 1)
                mainHandler.post {
                    if (trime.isHardwareKeyboardModeActive) {
                        trime.onHardwareOptionChanged(option, value)
                    } else {
                        trime.textInputManager.onOptionChanged(option, value)
                    }
                }
            }
        }
    }
}
