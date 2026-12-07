package com.hazukieq.hkrime.data

/**
 * System-level defaults for behavior, floating preedit layout, baseline dimensions, and fallback colors.
 */
object ThemeDefaults {

    /**
     * System-level defaults for behavior, floating preedit layout, and baseline dimensions.
     */
    @JvmStatic
    fun systemStyleDefaults(): Map<String, Any> = linkedMapOf(
        // Behavior & system
        "locale" to "zh_CN",
        "auto_caps" to false,
        "reset_ascii_mode" to true,
        "proximity_correction" to true,
        "vertical_correction" to -5,
        "background_dim_amount" to 0.5,
        "root_background" to "keyboard_back_color",
        "color_scheme" to "default",
        "horizontal" to true,
        "enter_label_mode" to 0,
        "enter_labels" to linkedMapOf(
            "go" to "前往",
            "done" to "完成",
            "next" to "下个",
            "pre" to "上个",
            "search" to "搜索",
            "send" to "发送",
            "default" to "Enter",
        ),
        // Baseline keyboard dimensions
        "keyboard_height" to 250,
        "keyboard_height_land" to 200,
        "key_width" to 10.0,
        "key_height" to 48,
        "horizontal_gap" to 4,
        "vertical_gap" to 7,
        "round_corner" to 7,
        "key_text_size" to 24,
        "key_long_text_size" to 18,
        "symbol_text_size" to 10,
        "key_press_offset_x" to 2,
        "key_press_offset_y" to 2,
        // Baseline candidate dimensions
        "candidate_view_height" to 28,
        "candidate_text_size" to 22,
        "candidate_padding" to 5,
        "candidate_spacing" to 0.5,
        "comment_text_size" to 20,
        "comment_height" to 20,
        "comment_on_top" to true,
        // Default layout ID per standard keyboard type
        "keyboard_defaults" to linkedMapOf(
            KeyboardLayoutResolver.TYPE_12KEY to "hakka_12key",
            KeyboardLayoutResolver.TYPE_QWERTY to "letter",
            KeyboardLayoutResolver.TYPE_9KEY to "pinyin_9key",
            KeyboardLayoutResolver.TYPE_WUBI to "wubi_qwerty",
            KeyboardLayoutResolver.TYPE_STROKE to "stroke_9key",
            KeyboardLayoutResolver.TYPE_BOPOMOFO to "bopomofo_kbd",
        ),
    )

    /**
     * Built-in safety-net color fallback chain used only if `fallback_colors.yaml` is missing.
     */
    @JvmStatic
    fun defaultFallbackColors(): Map<String, String> = linkedMapOf(
        "keyboard_back_color" to "back_color",
        "root_background" to "keyboard_back_color",
        "border_color" to "keyboard_back_color",
        "key_border_color" to "border_color",
        "candidate_separator_color" to "border_color",
        "shadow_color" to "border_color",
        "candidate_background" to "back_color",
        "text_back_color" to "back_color",
        "hilited_back_color" to "back_color",
        "hilited_candidate_back_color" to "back_color",
        "key_back_color" to "back_color",
        "long_text_back_color" to "key_back_color",
        "key_symbol_color" to "key_text_color",
        "off_key_back_color" to "border_color",
        "off_key_text_color" to "key_text_color",
        "on_key_back_color" to "hilited_key_back_color",
        "on_key_text_color" to "hilited_key_text_color",
        "hilited_key_symbol_color" to "hilited_key_text_color",
        "hilited_off_key_back_color" to "hilited_key_back_color",
        "hilited_on_key_back_color" to "hilited_key_back_color",
        "hilited_off_key_text_color" to "hilited_key_text_color",
        "hilited_on_key_text_color" to "hilited_key_text_color",
        "preview_back_color" to "key_back_color",
        "preview_text_color" to "key_text_color",
        "candidate_text_color" to "key_text_color",
        "comment_text_color" to "key_symbol_color",
        "text_color" to "comment_text_color",
        "label_color" to "comment_text_color",
        "hilited_comment_text_color" to "comment_text_color",
        "hilited_candidate_text_color" to "hilited_key_back_color",
        "hilited_text_color" to "hilited_candidate_text_color",
        "hilited_label_color" to "hilited_candidate_text_color",
    )
}
