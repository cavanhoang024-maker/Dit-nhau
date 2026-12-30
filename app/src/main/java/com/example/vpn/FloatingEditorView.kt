package com.example.vpn

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.example.model.DesyncButtonItem
import com.example.model.DesyncMode
import com.example.model.DirectionFilter
import com.example.model.ProtocolFilter
import com.example.model.formatBitrateShort
import kotlin.math.abs

/**
 * Compact dark floating configuration panel matching the 3 core modes (Freeze, Tele, Lag Switch)
 * with independent TX/RX traffic & packet controls directly over the active app.
 */
object FloatingEditorView {

    private val BG_DARK = Color.parseColor("#EA0C1320")
    private val CARD_BG = Color.parseColor("#CC162235")
    private val STROKE_SUBTLE = Color.parseColor("#FF25354F")
    private val TEXT_PRIMARY = Color.parseColor("#FFEDF3FF")
    private val TEXT_MUTED = Color.parseColor("#FF8FA1B8")
    private val CYAN = Color.parseColor("#FF00E5FF")
    private val AMBER = Color.parseColor("#FFFFB300")
    private val VIOLET = Color.parseColor("#FFB388FF")
    private val CORAL = Color.parseColor("#FFFF4D6D")
    private val EMERALD = Color.parseColor("#FF00E676")

    @SuppressLint("ClickableViewAccessibility", "UseSwitchCompatOrMaterialCode")
    fun create(
        context: Context,
        initial: DesyncButtonItem,
        windowManager: WindowManager,
        params: WindowManager.LayoutParams,
        onUpdate: (DesyncButtonItem) -> Unit,
        onFlushQueue: () -> Unit,
        onHideBubble: () -> Unit,
        onOpenFullApp: () -> Unit,
        onPositionChanged: (Int, Int) -> Unit,
        onDismiss: () -> Unit
    ): View {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()

        var current = initial
        val accent = initial.accent.hex.toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * d
                setColor(BG_DARK)
                setStroke((1.5f * d).toInt().coerceAtLeast(1), accent)
            }
            elevation = 16f * d
        }

        // --- Draggable Header ---
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }

        val dot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
        }

        val title = TextView(context).apply {
            text = current.name
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        }

        val enabledSwitch = Switch(context).apply {
            isChecked = current.enabled
            setOnCheckedChangeListener { _, checked ->
                current = current.copy(enabled = checked)
                onUpdate(current)
            }
        }

        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) }
            setOnClickListener { onDismiss() }
        }

        header.addView(dot)
        header.addView(title)
        header.addView(enabledSwitch)
        header.addView(closeBtn)

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var dragging = false
        val slop = 6f * d
        header.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - touchX
                    val dy = ev.rawY - touchY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        val maxX = (context.resources.displayMetrics.widthPixels - params.width).coerceAtLeast(0)
                        val maxY = (context.resources.displayMetrics.heightPixels - root.height.coerceAtLeast(dp(160))).coerceAtLeast(24)
                        params.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (startY + dy.toInt()).coerceIn(24, maxY)
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) onPositionChanged(params.x, params.y)
                    true
                }
                else -> false
            }
        }

        root.addView(header)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(300)
            )
            isVerticalScrollBarEnabled = false
        }

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun createChipRow(
            items: List<Pair<String, Boolean>>,
            onClick: (Int) -> Unit
        ): Pair<HorizontalScrollView, (Int) -> Unit> {
            val hsv = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val views = mutableListOf<TextView>()

            fun restyle(selectedIdx: Int) {
                views.forEachIndexed { idx, tv ->
                    val active = idx == selectedIdx
                    tv.setTextColor(if (active) Color.parseColor("#070C14") else TEXT_PRIMARY)
                    tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    tv.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 10f * d
                        setColor(if (active) accent else CARD_BG)
                        setStroke(dp(1), if (active) accent else STROKE_SUBTLE)
                    }
                }
            }

            items.forEachIndexed { idx, (label, selected) ->
                val tv = TextView(context).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    minHeight = dp(40)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) }
                    setOnClickListener {
                        restyle(idx)
                        onClick(idx)
                    }
                }
                views.add(tv)
                row.addView(tv)
                if (selected) restyle(idx)
            }
            if (items.none { it.second }) restyle(-1)
            hsv.addView(row)
            return hsv to ::restyle
        }

        fun addSectionLabel(parent: LinearLayout, textStr: String) {
            parent.addView(
                TextView(context).apply {
                    text = textStr
                    setTextColor(TEXT_MUTED)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(0, dp(4), 0, dp(3))
                }
            )
        }

        fun makeSwitchRow(labelText: String, initialChecked: Boolean, onToggle: (Boolean) -> Unit): View {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(4), dp(10), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * d
                    setColor(CARD_BG)
                    setStroke(dp(1), STROKE_SUBTLE)
                }
            }
            val lbl = TextView(context).apply {
                text = labelText
                setTextColor(TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val sw = Switch(context).apply {
                isChecked = initialChecked
                setOnCheckedChangeListener { _, checked -> onToggle(checked) }
            }
            row.addView(lbl)
            row.addView(sw)
            return row
        }

        fun makeSlider(
            label: String,
            min: Int,
            max: Int,
            initialVal: Int,
            step: Int,
            color: Int,
            format: (Int) -> String,
            onChange: (Int) -> Unit
        ): View {
            val wrap = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5) }
            }
            val top = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val lbl = TextView(context).apply {
                text = label
                setTextColor(TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val valTv = TextView(context).apply {
                text = format(initialVal)
                setTextColor(color)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.MONOSPACE
            }
            top.addView(lbl)
            top.addView(valTv)

            val steps = ((max - min) / step).coerceAtLeast(1)
            val sb = SeekBar(context).apply {
                this.max = steps
                progress = ((initialVal - min) / step).coerceIn(0, steps)
                progressTintList = ColorStateList.valueOf(color)
                thumbTintList = ColorStateList.valueOf(color)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = min + p * step
                        valTv.text = format(v)
                        if (fromUser) onChange(v)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            wrap.addView(top)
            wrap.addView(sb)
            return wrap
        }

        val lagSwitchGroup = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        lagSwitchGroup.addView(
            makeSwitchRow("Lag Switch: Ngắt (Drop) thay vì Giữ", current.config.lagSwitchDropMode) { checked ->
                current = current.copy(config = current.config.copy(lagSwitchDropMode = checked))
                onUpdate(current)
            }
        )
        lagSwitchGroup.addView(
            makeSlider(
                "Tự nhả an toàn",
                0,
                15000,
                current.config.lagSwitchAutoOffMs.coerceIn(0, 15000),
                500,
                CORAL,
                { if (it <= 0) "Thủ công" else "$it ms" }
            ) { v ->
                current = current.copy(config = current.config.copy(lagSwitchAutoOffMs = v))
                onUpdate(current)
            }
        )

        // Dedicated V3 dynamic tuning group
        val v3Group = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun rebuildV3Controls(mode: DesyncMode) {
            v3Group.removeAllViews()
            when (mode) {
                DesyncMode.FREEZE_V3 -> {
                    addSectionLabel(v3Group, "Freeze V3 (Cố định • 0 random)")
                    v3Group.addView(
                        makeSlider("Nhịp xả khi tắt", 0, 50, current.config.replayIntervalMs.coerceIn(0, 50), 2, CYAN, { if (it <= 0) "Ngay" else "$it ms" }) { v ->
                            current = current.copy(config = current.config.copy(replayIntervalMs = v))
                            onUpdate(current)
                        }
                    )
                    v3Group.visibility = View.VISIBLE
                }
                DesyncMode.GHOST_V3 -> {
                    addSectionLabel(v3Group, "Ghost V3 nâng cao")
                    v3Group.addView(
                        makeSwitchRow("Ngắt nhánh (Short-circuit)", current.config.shortCircuit) { checked ->
                            current = current.copy(config = current.config.copy(shortCircuit = checked))
                            onUpdate(current)
                        }
                    )
                    v3Group.addView(
                        makeSwitchRow("Bỏ qua 53/80/443/7k–10k", current.config.bypassCommonPorts) { checked ->
                            current = current.copy(config = current.config.copy(bypassCommonPorts = checked))
                            onUpdate(current)
                        }
                    )
                    v3Group.addView(
                        makeSlider("Bỏ qua payload nhỏ", 0, 120, current.config.bypassMinPayloadBytes.coerceIn(0, 120), 5, EMERALD, { if (it <= 0) "Tắt" else "≤${it}B" }) { v ->
                            current = current.copy(config = current.config.copy(bypassMinPayloadBytes = v))
                            onUpdate(current)
                        }
                    )
                    v3Group.visibility = View.VISIBLE
                }
                DesyncMode.TELE_V3 -> {
                    addSectionLabel(v3Group, "Tele V3 nâng cao")
                    val teleModes = listOf(1 to "M1", 2 to "M2(70%)", 4 to "M4", 9 to "M9", 0 to "Pass")
                    val (tRow, _) = createChipRow(teleModes.map { it.second to (current.config.teleMode == it.first) }) { idx ->
                        current = current.copy(config = current.config.copy(teleMode = teleModes[idx].first))
                        onUpdate(current)
                    }
                    v3Group.addView(tRow)
                    v3Group.addView(
                        makeSwitchRow("Heuristic byte[+offset]", current.config.heuristicEnabled) { checked ->
                            current = current.copy(config = current.config.copy(heuristicEnabled = checked))
                            onUpdate(current)
                        }
                    )
                    v3Group.addView(
                        makeSlider("Offset byte", 0, 32, current.config.heuristicByteOffset.coerceIn(0, 32), 1, AMBER, { "+$it" }) { v ->
                            current = current.copy(config = current.config.copy(heuristicByteOffset = v))
                            onUpdate(current)
                        }
                    )
                    v3Group.addView(
                        makeSlider("Ngưỡng unsigned ≤", 0, 255, current.config.heuristicThreshold.coerceIn(0, 255), 1, AMBER, { "≤$it" }) { v ->
                            current = current.copy(config = current.config.copy(heuristicThreshold = v))
                            onUpdate(current)
                        }
                    )
                    v3Group.addView(
                        makeSlider("Nhịp replay khi tắt", 0, 50, current.config.replayIntervalMs.coerceIn(0, 50), 2, CYAN, { if (it <= 0) "Ngay" else "$it ms" }) { v ->
                            current = current.copy(config = current.config.copy(replayIntervalMs = v))
                            onUpdate(current)
                        }
                    )
                    v3Group.visibility = View.VISIBLE
                }
                else -> {
                    v3Group.visibility = View.GONE
                }
            }
        }

        fun syncModeVisibility(mode: DesyncMode) {
            lagSwitchGroup.visibility = if (mode == DesyncMode.LAG_SWITCH) View.VISIBLE else View.GONE
            rebuildV3Controls(mode)
        }

        // 3 Core V3 Modes + Classic Modes
        addSectionLabel(body, "Chế độ")
        val modes = DesyncMode.entries
        val (modeRow, _) = createChipRow(modes.map { it.shortTitle to (current.config.mode == it) }) { idx ->
            val chosen = modes[idx]
            val updated = when (chosen) {
                DesyncMode.FREEZE_V3 -> com.example.model.DefaultDesyncButtons.freezeV3Config()
                DesyncMode.GHOST_V3 -> com.example.model.DefaultDesyncButtons.ghostV3Config()
                DesyncMode.TELE_V3 -> com.example.model.DefaultDesyncButtons.teleV3Config()
                DesyncMode.FREEZE -> current.config.copy(
                    mode = chosen,
                    directionFilter = DirectionFilter.DOWNLINK_RX,
                    flushOnStop = true
                )
                DesyncMode.TELE -> current.config.copy(
                    mode = chosen,
                    directionFilter = DirectionFilter.UPLINK_TX,
                    flushOnStop = true
                )
                DesyncMode.LAG_SWITCH -> current.config.copy(
                    mode = chosen,
                    flushOnStop = true
                )
            }
            current = current.copy(config = updated)
            syncModeVisibility(chosen)
            onUpdate(current)
        }
        body.addView(modeRow)

        // Hold & Release
        body.addView(
            makeSwitchRow("Giữ liên tục khi bật", current.config.continuousHold) { checked ->
                current = current.copy(config = current.config.copy(continuousHold = checked))
                onUpdate(current)
            }
        )
        body.addView(
            makeSwitchRow("Xả gói khi tắt nút", current.config.flushOnStop) { checked ->
                current = current.copy(config = current.config.copy(flushOnStop = checked))
                onUpdate(current)
            }
        )
        body.addView(v3Group)
        body.addView(lagSwitchGroup)
        syncModeVisibility(current.config.mode)

        // Protocol & Direction
        addSectionLabel(body, "Giao thức & Chiều")
        val (protoRow, _) = createChipRow(ProtocolFilter.entries.map { it.label to (current.config.protocolFilter == it) }) { idx ->
            current = current.copy(config = current.config.copy(protocolFilter = ProtocolFilter.entries[idx]))
            onUpdate(current)
        }
        body.addView(protoRow)
        val (dirRow, _) = createChipRow(DirectionFilter.entries.map { it.label to (current.config.directionFilter == it) }) { idx ->
            current = current.copy(config = current.config.copy(directionFilter = DirectionFilter.entries[idx]))
            onUpdate(current)
        }
        body.addView(dirRow)

        // Traffic TX / RX
        addSectionLabel(body, "Lưu lượng TX / RX")
        body.addView(
            makeSlider("Trễ TX (Gửi)", 0, 5000, current.config.baseDelayMs.coerceIn(0, 5000), 50, EMERALD, { "$it ms" }) { v ->
                current = current.copy(config = current.config.copy(baseDelayMs = v))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("Trễ RX (Nhận)", 0, 5000, current.config.rxDelayMs.coerceIn(0, 5000), 50, CYAN, { "$it ms" }) { v ->
                current = current.copy(config = current.config.copy(rxDelayMs = v))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("Loss TX (Gửi)", 0, 100, current.config.packetLossPercent, 1, CORAL, { "$it%" }) { v ->
                current = current.copy(config = current.config.copy(packetLossPercent = v))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("Loss RX (Nhận)", 0, 100, current.config.rxLossPercent, 1, VIOLET, { "$it%" }) { v ->
                current = current.copy(config = current.config.copy(rxLossPercent = v))
                onUpdate(current)
            }
        )

        val rateStepsBps = longArrayOf(
            0L, 512L, 1_000L, 2_000L, 4_000L, 8_000L,
            16_000L, 32_000L, 64_000L, 128_000L, 256_000L, 512_000L, 1_000_000L
        )
        val initTxRateIdx = rateStepsBps.indexOfFirst { it >= current.config.bitrateCapBps }.let {
            if (it >= 0) it else rateStepsBps.lastIndex
        }
        val initRxRateIdx = rateStepsBps.indexOfFirst { it >= current.config.rxBitrateCapBps }.let {
            if (it >= 0) it else rateStepsBps.lastIndex
        }
        body.addView(
            makeSlider(
                "Băng thông TX",
                0,
                rateStepsBps.lastIndex,
                initTxRateIdx,
                1,
                EMERALD,
                { idx -> formatBitrateShort(rateStepsBps[idx.coerceIn(0, rateStepsBps.lastIndex)], 0) }
            ) { idx ->
                current = current.copy(config = current.config.copy(bitrateCapBps = rateStepsBps[idx], bandwidthCapKbps = 0))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider(
                "Băng thông RX",
                0,
                rateStepsBps.lastIndex,
                initRxRateIdx,
                1,
                CYAN,
                { idx -> formatBitrateShort(rateStepsBps[idx.coerceIn(0, rateStepsBps.lastIndex)], 0) }
            ) { idx ->
                current = current.copy(config = current.config.copy(rxBitrateCapBps = rateStepsBps[idx]))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("PPS tối đa TX", 0, 500, current.config.txPpsCap.coerceIn(0, 500), 5, EMERALD, { if (it <= 0) "Tắt" else "$it pps" }) { v ->
                current = current.copy(config = current.config.copy(txPpsCap = v))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("PPS tối đa RX", 0, 500, current.config.rxPpsCap.coerceIn(0, 500), 5, CYAN, { if (it <= 0) "Tắt" else "$it pps" }) { v ->
                current = current.copy(config = current.config.copy(rxPpsCap = v))
                onUpdate(current)
            }
        )

        // Packet / Fake
        addSectionLabel(body, "Gói Packet / Fake")
        body.addView(
            makeSlider("Fake / Lặp (%)", 0, 100, current.config.duplicatePercent, 5, EMERALD, { "$it%" }) { v ->
                current = current.copy(config = current.config.copy(duplicatePercent = v))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("Số bản lặp", 1, 8, current.config.duplicateCount.coerceIn(1, 8), 1, AMBER, { "×$it" }) { v ->
                current = current.copy(config = current.config.copy(duplicateCount = v))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("Đảo gói (Reorder)", 0, 32, current.config.reorderDepth.coerceIn(0, 32), 1, VIOLET, { "$it pkt" }) { v ->
                current = current.copy(config = current.config.copy(reorderDepth = v))
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("Giữ chu kỳ (Hold)", 50, 10000, current.config.burstHoldMs.coerceIn(50, 10000), 50, AMBER, { "$it ms" }) { v ->
                current = current.copy(config = current.config.copy(burstHoldMs = v))
                onUpdate(current)
            }
        )

        addSectionLabel(body, "Nút nổi")
        body.addView(
            makeSlider("Cỡ nút nổi", 42, 96, current.floatSizeDp, 2, accent, { "$it dp" }) { v ->
                current = current.copy(floatSizeDp = v)
                onUpdate(current)
            }
        )
        body.addView(
            makeSlider("Độ trong suốt", 35, 100, (current.floatAlpha * 100).toInt(), 5, accent, { "$it%" }) { v ->
                current = current.copy(floatAlpha = v / 100f)
                onUpdate(current)
            }
        )

        scroll.addView(body)
        root.addView(scroll)

        // --- Compact Bottom Action Row ---
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }

        fun footerBtn(label: String, bgColor: Int, txtColor: Int, weight: Float, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                setTextColor(txtColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setPadding(dp(6), dp(10), dp(6), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
                    leftMargin = dp(3)
                    rightMargin = dp(3)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * d
                    setColor(bgColor)
                    setStroke(dp(1), STROKE_SUBTLE)
                }
                setOnClickListener { onClick() }
            }

        footer.addView(footerBtn("Xả", CARD_BG, CYAN, 0.85f) { onFlushQueue() })
        footer.addView(footerBtn("Ẩn", CARD_BG, CORAL, 0.85f) { onHideBubble() })
        footer.addView(footerBtn("App", CARD_BG, TEXT_PRIMARY, 0.85f) { onOpenFullApp() })
        footer.addView(footerBtn("Xong", accent, Color.parseColor("#070C14"), 1.25f) { onDismiss() })

        root.addView(footer)
        return root
    }
}
