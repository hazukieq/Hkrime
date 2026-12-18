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
 * 從 [Hkrime] 抽離，讓 [Hkrime] 專注於 JNI 契約與線程安全會話操作。
 */
internal object HkrimeLifecycle {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun clearMainCallbacks() {
        mainHandler.removeCallbacksAndMessages(null)
    }

    fun notifyRejectedSchema(message: String) {
        mainHandler.post { ToastUtils.showLong(message) }
    }

    fun initSchema() {
        val schemaList = Hkrime.get_schema_list()
        Hkrime.setSchemaList(schemaList)
        var schemaId = Hkrime.getSchemaId()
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
                if (fallbackId != null && Hkrime.select_schema(fallbackId)) {
                    schemaId = Hkrime.getSchemaId()
                } else {
                    Timber.e("initSchema: no compliant schema available, refusing legacy %s", schemaId)
                    schemaId = ".default"
                }
            }
        }
        Timber.d("initSchema() HkrimeSchema")
        Hkrime.setActiveSchema(Hkrime.HkrimeSchema(schemaId))
        if (schemaId.isNotEmpty() && schemaId != ".default") {
            try {
                val general = AppPrefs.defaultInstance().general
                if (schemaId != general.lastActiveSchemaId) {
                    general.lastActiveSchemaId = schemaId
                }
                val kbType = HkrimeSchemaMeta.getSchemaKeyboardType(schemaId)
                if (kbType != general.lastActiveKeyboardType) {
                    general.lastActiveKeyboardType = kbType
                }
                val compatTypes = HkrimeSchemaMeta.getSchemaCompatibleKeyboardTypes(schemaId)
                val hwSupported = KeyboardLayoutResolver.supportsPhysicalKeyboard(compatTypes)
                if (hwSupported != general.lastActiveHardwareSupported) {
                    general.lastActiveHardwareSupported = hwSupported
                }
            } catch (_: Throwable) {
            }
        }
        if (!Hkrime.isHardwareModeActive()) {
            TwelveKeyPreedit.updatePhonology(PhonologySpec.fromJson(Hkrime.get_phonology_spec()))
        }
        if (Hkrime.isOnMessage()) {
            // 正在 librime Service::Notify 回調內（持有非遞歸 Service::mutex_）：
            // 同步調用 set_option 會再次觸發 Service::Notify 造成主線程自死鎖，延後到主線程下一幀執行。
            // Switch the Kotlin context immediately, before the deferred native options.
            activateNeuralSchema(HkrimeSchemaMeta.sentenceSchema(schemaId))
            mainHandler.post { Hkrime.syncGlobalSwitches() }
        } else {
            syncGlobalSwitchesLocked(schemaId)
        }
        Timber.d("initSchema() getStatus")
        Hkrime.refreshStatus()
        Timber.d("initSchema() done")
    }

    private fun setOptionIfChanged(name: String, want: Boolean) {
        if (Hkrime.get_option(name) != want) {
            Hkrime.set_option(name, want)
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
            val schema = HkrimeSchemaMeta.sentenceSchema(schemaId)
            val mandarin = activateNeuralSchema(schema)
            val kb = AppPrefs.defaultInstance().keyboard
            val wantTrad = kb.globalTraditionalOutput
            // hkrime-core DecorateDisplay() automatically converts hans->hant when FLAG_TRADITIONAL
            // is set and hant->hans when cleared, so pass wantTrad directly.
            setOptionIfChanged("traditionalization", wantTrad)
            setOptionIfChanged("global_emoji", kb.globalEmojiEnabled)
            setOptionIfChanged("global_ywz", kb.globalYwzEnabled)
            setOptionIfChanged("global_custom_phrase", kb.globalCustomPhraseEnabled)
            setOptionIfChanged("hkrime_grammar_off", schema == null || !kb.isSchemaGrammarEnabled(schemaId))
            val neuralOn = kb.neuralRerankerEnabled
            setOptionIfChanged("neural_lm", neuralOn)
            setOptionIfChanged("neural_learning", neuralOn)
            setOptionIfChanged("hkrime_neural_mandarin", mandarin)
            val fuzzyParts = ArrayList<String>(8)
            if (kb.onctFuzzyMN) fuzzyParts.add("@m=n")
            if (kb.onctFuzzyPT) fuzzyParts.add("@p=t")
            if (kb.onctFuzzyNNg) fuzzyParts.add("@n=ng")
            if (kb.onctCorrections) {
                fuzzyParts.add("@gn>ng")
                fuzzyParts.add("@na>an")
                fuzzyParts.add("@ma>am")
                fuzzyParts.add("@ni>in")
                fuzzyParts.add("@mi>im")
                fuzzyParts.add("~ht>th")
                fuzzyParts.add("~zn>nz")
            }
            val customRules = kb.onctCustomRules.trim()
            if (customRules.isNotEmpty()) fuzzyParts.add(customRules)
            Hkrime.setFuzzyRules(fuzzyParts.joinToString(","))
        } catch (t: Throwable) {
            Timber.w(t, "syncGlobalSwitchesLocked skipped")
        }
    }

    fun checkMaintenance(fullCheck: Boolean) {
        val t0 = System.nanoTime()
        val started = Hkrime.start_maintenance(fullCheck)
        val t1 = System.nanoTime()
        val maint = Hkrime.is_maintenance_mode()
        Timber.i(
            "Hkrime.check(%b): start_maintenance=%b(%dms) maintenance_mode=%b",
            fullCheck,
            started,
            (t1 - t0) / 1_000_000,
            maint,
        )
        if (started && maint) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                Hkrime.setMaintenancePending(true)
                Timber.w("Hkrime.check: maintenance pending -> run in background, UI keeps responsive")
                val worker = Thread({ runMaintenanceInBackground() }, "rime-maintenance")
                worker.isDaemon = true
                worker.start()
                return
            }
            Hkrime.join_maintenance_thread()
            Timber.i("Hkrime.check: joined maintenance in %dms", (System.nanoTime() - t1) / 1_000_000)
        }
    }

    private fun runMaintenanceInBackground() {
        val t0 = System.nanoTime()
        try {
            Hkrime.join_maintenance_thread()
            Timber.i("Hkrime: background maintenance finished in %dms", (System.nanoTime() - t0) / 1_000_000)
        } catch (e: Throwable) {
            Timber.e(e, "Hkrime: background maintenance failed")
        }
        mainHandler.post {
            synchronized(Hkrime.ENGINE_LOCK) {
                try {
                    if (!Hkrime.isSelfActive()) return@post
                    if (!Hkrime.find_session() && Hkrime.create_session() == 0) {
                        Timber.wtf("Hkrime: create session failed after maintenance")
                        return@post
                    }
                    // 必須先清除 maintenancePending 再調用 initSchema()，否則 getSchemaId() 會誤返 ".default"
                    Hkrime.setMaintenancePending(false)
                    initSchema()
                    Hkrime.setKeyboardRebindPending(true)
                    Timber.i("Hkrime: re-initialized after background maintenance (schema=%s)", Hkrime.getSchemaId())
                } catch (e: Throwable) {
                    Timber.e(e, "Hkrime: re-init after maintenance failed")
                    return@post
                }
            }
            rebindKeyboardWhenServiceReady(0)
        }
    }

    private fun rebindKeyboardWhenServiceReady(attempt: Int) {
        if (attempt > 40) {
            Timber.w("Hkrime: give up rebinding keyboard (service not ready)")
            return
        }
        val trime = Trime.getServiceOrNull()
        if (trime != null && trime.isInputViewReady) {
            try {
                trime.initKeyboard()
            } catch (e: Throwable) {
                Timber.w(e, "Hkrime: rebind keyboard failed")
            }
            Hkrime.setKeyboardRebindPending(false)
            Timber.i("Hkrime: keyboard rebound after background maintenance (attempt=%d)", attempt)
            return
        }
        mainHandler.postDelayed({ rebindKeyboardWhenServiceReady(attempt + 1) }, 150)
    }

    fun dispatchNotification(messageType: String?, messageValue: String?) {
        val event = HkrimeEvent.create(messageType.orEmpty(), messageValue.orEmpty())
        if (event !is HkrimeEvent.UnknownEvent) {
            Timber.i("Notification: %s", event)
        }
        val trime = Trime.getServiceOrNull()
        if (event is HkrimeEvent.SchemaEvent) {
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
        } else if (event is HkrimeEvent.OptionEvent) {
            Hkrime.refreshStatus()
            Hkrime.getContexts() // 切換中英文、簡繁體時更新候選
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
