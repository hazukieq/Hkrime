package com.hazukieq.hkrime.settings.fragments

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.symbol.SymbolRepository
import java.util.Collections

/**
 * 符号与表情分类管理独立页面：
 * - 按住右侧三杠手柄自由拖拽排序（实时自动保存）
 * - 点击左侧开关控制显示/隐藏（至少保留 1 项）
 * - 点击任意分类进入编辑：直接添加/删除单个符号、删除自定义分类或恢复内置分类默认
 * - 底部支持新增自定义分类
 */
class SymbolTabsFragment : Fragment() {

    private data class RowState(
        var category: SymbolRepository.SymbolCategory,
        var enabled: Boolean,
    )

    private val prefs = AppPrefs.defaultInstance()
    private val userDir: String get() = prefs.conf.userDataDir
    private val rows = ArrayList<RowState>()
    private lateinit var adapter: CategoryRowAdapter
    private lateinit var touchHelper: ItemTouchHelper

    private var night: Boolean = false
    private val pageBg: Int get() = if (night) 0xFF000000.toInt() else 0xFFF2F2F7.toInt()
    private val cardBg: Int get() = if (night) 0xFF1C1C1E.toInt() else Color.WHITE
    private val groupedFill: Int get() = if (night) 0xFF2C2C2E.toInt() else 0xFFF2F2F7.toInt()
    private val dragHighlight: Int get() = if (night) 0xFF2C2C2E.toInt() else 0xFFF5F8FF.toInt()
    private val inkPrimary: Int get() = if (night) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()
    private val inkSecondary: Int get() = 0xFF8E8E93.toInt()
    private val hairline: Int get() = if (night) 0xFF38383A.toInt() else 0xFFE5E5EA.toInt()
    private val ringStroke: Int get() = if (night) 0xFF48484A.toInt() else 0xFFC7C7CC.toInt()
    private val accent: Int get() = if (night) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
    private val accentSoft: Int get() = if (night) 0x260A84FF else 0x1A007AFF
    private val danger: Int get() = if (night) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
    private val rippleTint: Int get() = if (night) 0x22FFFFFF else 0x14000000

    override fun onResume() {
        super.onResume()
        activity?.title = getString(R.string.looks__symbol_tabs_title)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        reloadData(ctx)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBg)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }

        // Top tip
        root.addView(
            TextView(ctx).apply {
                text = "按住右侧 ☰ 拖动排序，点击分类可增删符号"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(inkSecondary)
                setPadding(dp(4), dp(2), dp(4), dp(10))
            },
        )

        // Main draggable list card
        val listCard = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(cardBg)
            }
            clipToOutline = true
        }

        adapter = CategoryRowAdapter(ctx)
        val recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@SymbolTabsFragment.adapter
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun isLongPressDragEnabled(): Boolean = false

            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.adapterPosition
                val to = target.adapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION || from == to) {
                    return false
                }
                Collections.swap(rows, from, to)
                adapter.notifyItemMoved(from, to)
                return true
            }

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    viewHolder.itemView.setBackgroundColor(dragHighlight)
                    viewHolder.itemView.elevation = dp(6).toFloat()
                }
            }

            override fun clearView(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(rv, viewHolder)
                viewHolder.itemView.elevation = 0f
                viewHolder.itemView.background = makeRowRipple()
                saveOrderAndHidden()
                adapter.notifyDataSetChanged()
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        }
        touchHelper = ItemTouchHelper(callback).also { it.attachToRecyclerView(recycler) }
        listCard.addView(recycler)

        root.addView(
            listCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )

        // Bottom "+ 新增分类" card button
        val addButton = TextView(ctx).apply {
            text = "+ 新增分类"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(accent)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = RippleDrawable(
                ColorStateList.valueOf(rippleTint),
                GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(cardBg)
                },
                null,
            )
            setOnClickListener { showAddCategoryDialog(ctx) }
        }
        root.addView(
            addButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48),
            ).apply {
                topMargin = dp(12)
            },
        )

        return root
    }

    private fun reloadData(ctx: Context) {
        val hidden = prefs.looks.symbolTabHidden
        val all = SymbolRepository.loadCategories(
            context = ctx,
            userDataDir = userDir,
            order = prefs.looks.symbolTabOrder,
            hidden = hidden,
            includeHidden = true,
        )
        rows.clear()
        for (cat in all) {
            rows.add(RowState(cat, enabled = cat.title !in hidden))
        }
    }

    private fun saveOrderAndHidden() {
        prefs.looks.symbolTabOrder = rows.map { it.category.title }
        prefs.looks.symbolTabHidden = rows.filter { !it.enabled }.map { it.category.title }.toSet()
    }

    // ── Main List Adapter ────────────────────────────────────────────────────

    private inner class CategoryRowAdapter(private val ctx: Context) :
        RecyclerView.Adapter<CategoryRowAdapter.VH>() {

        inner class VH(
            val container: LinearLayout,
            val checkFrame: FrameLayout,
            val checkIcon: TextView,
            val titleView: TextView,
            val customBadge: TextView,
            val previewView: TextView,
            val dragHandle: DragHandleView,
            val divider: View,
        ) : RecyclerView.ViewHolder(container)

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val wrapper = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                background = makeRowRipple()
            }

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                setPadding(dp(14), dp(10), dp(10), dp(10))
            }

            // Left check circle
            val checkTouchArea = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    marginEnd = dp(8)
                }
            }
            val checkFrame = FrameLayout(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            }
            val checkIcon = TextView(ctx).apply {
                text = "✓"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(Color.WHITE)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            checkFrame.addView(checkIcon)
            checkTouchArea.addView(checkFrame)
            row.addView(checkTouchArea)

            // Middle: title + custom tag + preview
            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleLine = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleView = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setTextColor(inkPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val customBadge = TextView(ctx).apply {
                text = "自定义"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(accent)
                setPadding(dp(6), dp(1), dp(6), dp(1))
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(accentSoft)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = dp(6)
                }
                visibility = View.GONE
            }
            titleLine.addView(titleView)
            titleLine.addView(customBadge)

            val previewView = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(inkSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }
            textCol.addView(titleLine)
            textCol.addView(previewView)
            row.addView(textCol)

            // Chevron hint (tap row to edit)
            val chevron = TextView(ctx).apply {
                text = "›"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(ringStroke)
                gravity = Gravity.CENTER
                setPadding(dp(6), 0, dp(4), dp(2))
            }
            row.addView(chevron)

            // Right drag handle (☰)
            val dragHandle = DragHandleView(ctx, inkSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                contentDescription = "拖动排序"
            }
            row.addView(dragHandle)

            val divider = View(ctx).apply {
                setBackgroundColor(hairline)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(58)
                }
            }

            wrapper.addView(row)
            wrapper.addView(divider)

            val vh = VH(wrapper, checkFrame, checkIcon, titleView, customBadge, previewView, dragHandle, divider)

            checkTouchArea.setOnClickListener {
                val pos = vh.adapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val item = rows[pos]
                if (item.enabled && rows.count { it.enabled } <= 1) {
                    Toast.makeText(ctx, R.string.looks__symbol_tabs_keep_one, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                item.enabled = !item.enabled
                saveOrderAndHidden()
                notifyItemChanged(pos)
            }

            wrapper.setOnClickListener {
                val pos = vh.adapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                showEditCategoryDialog(ctx, pos)
            }

            return vh
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = rows[position]
            val cat = item.category

            holder.titleView.text = cat.title
            holder.titleView.alpha = if (item.enabled) 1f else 0.45f
            holder.customBadge.visibility = if (cat.isBundled) View.GONE else View.VISIBLE

            val sample = cat.items.take(8).joinToString(" ") { it.text }
            holder.previewView.text = "${cat.items.size} 项 · $sample"
            holder.previewView.alpha = if (item.enabled) 1f else 0.45f

            holder.checkFrame.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (item.enabled) {
                    setColor(accent)
                } else {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1.5f), ringStroke)
                }
            }
            holder.checkIcon.visibility = if (item.enabled) View.VISIBLE else View.GONE

            holder.divider.visibility = if (position == rows.lastIndex) View.GONE else View.VISIBLE

            holder.dragHandle.setOnTouchListener { v, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    touchHelper.startDrag(holder)
                }
                false
            }
        }
    }

    // ── Category Detail Editor Dialog (Add / Delete symbols, Delete/Reset category) ──

    private fun showEditCategoryDialog(ctx: Context, rowIndex: Int) {
        val state = rows.getOrNull(rowIndex) ?: return
        val workingItems = ArrayList(state.category.items)

        val dialog = Dialog(ctx).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val root = FrameLayout(ctx).apply { setOnClickListener { dialog.dismiss() } }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(cardBg)
            }
        }

        val titleView = TextView(ctx).apply {
            text = state.category.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(inkPrimary)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(18), dp(20), dp(2))
        }
        val subtitleView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(inkSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), dp(12))
        }
        fun refreshSubtitle() {
            subtitleView.text = "共 ${workingItems.size} 个符号 · 点击符号即可删除"
        }
        refreshSubtitle()

        card.addView(titleView)
        card.addView(subtitleView)
        card.addView(makeHairline(ctx, horizontal = true))

        // Add symbol input bar
        val addRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(10))
        }
        val addInput = EditText(ctx).apply {
            hint = "输入符号（空格分隔可一次加多个）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(inkPrimary)
            setHintTextColor(inkSecondary)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(groupedFill)
            }
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        val addBtn = TextView(ctx).apply {
            text = "添加"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF),
                GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(accent)
                },
                null,
            )
        }
        addRow.addView(
            addInput,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            },
        )
        addRow.addView(
            addBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        card.addView(addRow)

        // Symbol grid
        lateinit var chipAdapter: SymbolChipAdapter
        fun persistItems() {
            val saved = SymbolRepository.saveCategoryItems(userDir, state.category, workingItems)
            if (saved != null) {
                state.category = saved
                adapter.notifyItemChanged(rowIndex)
            }
            refreshSubtitle()
        }

        chipAdapter = SymbolChipAdapter(ctx, workingItems) { removeIdx ->
            if (workingItems.size <= 1) {
                Toast.makeText(ctx, "至少保留一个符号", Toast.LENGTH_SHORT).show()
                return@SymbolChipAdapter
            }
            workingItems.removeAt(removeIdx)
            chipAdapter.notifyItemRemoved(removeIdx)
            persistItems()
        }

        val gridHeight = (ctx.resources.displayMetrics.heightPixels * 0.42f)
            .toInt()
            .coerceIn(dp(220), dp(360))
        val grid = RecyclerView(ctx).apply {
            layoutManager = GridLayoutManager(ctx, 4)
            adapter = chipAdapter
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(dp(12), dp(2), dp(12), dp(10))
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                gridHeight,
            )
        }
        card.addView(grid)

        addBtn.setOnClickListener {
            val raw = addInput.text?.toString()?.trim().orEmpty()
            if (raw.isEmpty()) return@setOnClickListener
            val tokens = raw.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return@setOnClickListener
            val startPos = workingItems.size
            for (t in tokens) {
                workingItems.add(SymbolRepository.SymbolItem(t, null))
            }
            addInput.setText("")
            chipAdapter.notifyItemRangeInserted(startPos, tokens.size)
            grid.smoothScrollToPosition(workingItems.lastIndex)
            persistItems()
        }

        // Footer
        card.addView(makeHairline(ctx, horizontal = true))
        val footer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = dp(48)
        }
        if (state.category.isBundled) {
            footer.addView(
                makeFooterButton(ctx, "恢复默认", inkSecondary, bold = false) {
                    val restored = SymbolRepository.resetBundledCategory(ctx, userDir, state.category)
                    if (restored != null) {
                        state.category = restored
                        workingItems.clear()
                        workingItems.addAll(restored.items)
                        chipAdapter.notifyDataSetChanged()
                        adapter.notifyItemChanged(rowIndex)
                        refreshSubtitle()
                        Toast.makeText(ctx, "已恢复默认符号", Toast.LENGTH_SHORT).show()
                    }
                },
                LinearLayout.LayoutParams(0, dp(48), 1f),
            )
        } else {
            footer.addView(
                makeFooterButton(ctx, "删除分类", danger, bold = false) {
                    if (rows.size <= 1) {
                        Toast.makeText(ctx, R.string.looks__symbol_tabs_keep_one, Toast.LENGTH_SHORT).show()
                        return@makeFooterButton
                    }
                    SymbolRepository.deleteCustomCategory(userDir, state.category.fileName)
                    rows.removeAt(rowIndex)
                    if (rows.none { it.enabled } && rows.isNotEmpty()) {
                        rows[0].enabled = true
                    }
                    saveOrderAndHidden()
                    adapter.notifyDataSetChanged()
                    dialog.dismiss()
                },
                LinearLayout.LayoutParams(0, dp(48), 1f),
            )
        }
        footer.addView(makeHairline(ctx, horizontal = false))
        footer.addView(
            makeFooterButton(ctx, "完成", accent, bold = true) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        card.addView(footer)

        showCenteredDialog(ctx, dialog, root, card)
    }

    private inner class SymbolChipAdapter(
        private val ctx: Context,
        private val items: List<SymbolRepository.SymbolItem>,
        private val onRemove: (Int) -> Unit,
    ) : RecyclerView.Adapter<SymbolChipAdapter.VH>() {

        inner class VH(val box: FrameLayout, val label: TextView) : RecyclerView.ViewHolder(box)

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val box = FrameLayout(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(44),
                ).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                background = RippleDrawable(
                    ColorStateList.valueOf(rippleTint),
                    GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(groupedFill)
                    },
                    null,
                )
            }
            val label = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(inkPrimary)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(6), 0, dp(14), 0)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            val del = TextView(ctx).apply {
                text = "×"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(inkSecondary)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(2)
                    marginEnd = dp(2)
                }
            }
            box.addView(label)
            box.addView(del)
            val vh = VH(box, label)
            box.setOnClickListener {
                val pos = vh.adapterPosition
                if (pos != RecyclerView.NO_POSITION) onRemove(pos)
            }
            return vh
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.label.text = items[position].text
        }
    }

    // ── Add New Category Dialog ──────────────────────────────────────────────

    private fun showAddCategoryDialog(ctx: Context) {
        val dialog = Dialog(ctx).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val root = FrameLayout(ctx).apply { setOnClickListener { dialog.dismiss() } }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(cardBg)
            }
        }

        card.addView(
            TextView(ctx).apply {
                text = getString(R.string.looks__symbol_tabs_add)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(inkPrimary)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(20), dp(20), dp(14))
            },
        )

        fun styleField(et: EditText) {
            et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            et.setTextColor(inkPrimary)
            et.setHintTextColor(inkSecondary)
            et.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(groupedFill)
            }
            et.setPadding(dp(14), dp(11), dp(14), dp(11))
        }

        val titleInput = EditText(ctx).apply {
            hint = getString(R.string.looks__symbol_tabs_add_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            styleField(this)
        }
        val contentInput = EditText(ctx).apply {
            hint = getString(R.string.looks__symbol_tabs_add_content_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            styleField(this)
        }
        card.addView(
            titleInput,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(20)
                rightMargin = dp(20)
                bottomMargin = dp(10)
            },
        )
        card.addView(
            contentInput,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(20)
                rightMargin = dp(20)
                bottomMargin = dp(16)
            },
        )

        card.addView(makeHairline(ctx, horizontal = true))
        val footer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = dp(48)
        }
        footer.addView(
            makeFooterButton(ctx, getString(android.R.string.cancel), inkSecondary, bold = false) {
                dialog.dismiss()
            },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        footer.addView(makeHairline(ctx, horizontal = false))
        footer.addView(
            makeFooterButton(ctx, getString(android.R.string.ok), accent, bold = true) {
                val created = SymbolRepository.createCustomCategory(
                    userDataDir = userDir,
                    rawTitle = titleInput.text?.toString().orEmpty(),
                    rawContent = contentInput.text?.toString().orEmpty(),
                )
                if (created == null) {
                    Toast.makeText(ctx, R.string.looks__symbol_tabs_add_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    val existingIdx = rows.indexOfFirst { it.category.title == created.title }
                    if (existingIdx >= 0) {
                        rows[existingIdx] = RowState(created, enabled = true)
                    } else {
                        rows.add(RowState(created, enabled = true))
                    }
                    saveOrderAndHidden()
                    adapter.notifyDataSetChanged()
                    dialog.dismiss()
                }
            },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        card.addView(footer)

        showCenteredDialog(ctx, dialog, root, card)
    }

    // ── Helpers & Custom Drag Handle View ────────────────────────────────────

    private class DragHandleView(ctx: Context, color: Int) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                1.8f,
                ctx.resources.displayMetrics,
            )
            strokeCap = Paint.Cap.ROUND
            alpha = 180
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val halfW = width * 0.24f
            val gap = height * 0.13f
            canvas.drawLine(cx - halfW, cy - gap, cx + halfW, cy - gap, paint)
            canvas.drawLine(cx - halfW, cy, cx + halfW, cy, paint)
            canvas.drawLine(cx - halfW, cy + gap, cx + halfW, cy + gap, paint)
        }
    }

    private fun showCenteredDialog(ctx: Context, dialog: Dialog, root: FrameLayout, card: View) {
        val cardWidth = minOf(
            ctx.resources.displayMetrics.widthPixels - dp(40),
            dp(440),
        ).coerceAtLeast(dp(280))
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                topMargin = dp(24)
                bottomMargin = dp(24)
            },
        )
        dialog.setContentView(root)
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setDimAmount(if (night) 0.56f else 0.36f)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dialog.show()
    }

    private fun makeRowRipple(): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(rippleTint),
        ColorDrawable(cardBg),
        null,
    )

    private fun makeFooterButton(
        ctx: Context,
        label: String,
        color: Int,
        bold: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        gravity = Gravity.CENTER
        background = RippleDrawable(
            ColorStateList.valueOf(rippleTint),
            ColorDrawable(Color.TRANSPARENT),
            null,
        )
        setOnClickListener { onClick() }
    }

    private fun makeHairline(ctx: Context, horizontal: Boolean): View = View(ctx).apply {
        setBackgroundColor(hairline)
        layoutParams = if (horizontal) {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        } else {
            LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()
}
