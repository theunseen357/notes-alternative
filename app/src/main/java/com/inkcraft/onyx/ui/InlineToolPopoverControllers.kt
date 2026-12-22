package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.inkcraft.onyx.R
import com.inkcraft.onyx.databinding.ItemColorSwatchBinding
import com.inkcraft.onyx.databinding.ItemPenTypeIconBinding
import com.inkcraft.onyx.databinding.LayoutBrushItemBinding
import com.inkcraft.onyx.databinding.LayoutEraseSettingPopBinding
import com.inkcraft.onyx.databinding.LayoutPenSettingPopBinding
import com.inkcraft.onyx.pen.PenBundle
import com.inkcraft.onyx.pen.data.ShapeTexture
import com.inkcraft.onyx.pen.data.ShapeType
import com.inkcraft.onyx.pen.data.StrokeColor
import com.inkcraft.onyx.pen.erase.data.EraseType
import com.inkcraft.onyx.pen.erase.data.EraseTypes
import com.inkcraft.onyx.pen.erase.util.EraseUnits
import com.inkcraft.onyx.pen.erase.util.EraserTrackHelper
import com.inkcraft.onyx.pen.util.PenInfoUtils
import com.onyx.android.sdk.utils.ResManager
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Drives the in-canvas Pen Settings card inside [CanvasOverlayHost] with ZERO `PopupWindow`,
 * ZERO `leaveScribbleMode`, ZERO `PEN_PAUSE(3)`, and ZERO full-screen E-Ink refreshes!
 */
class InlinePenSettingsController(
    private val context: Context,
    private val binding: LayoutPenSettingPopBinding,
    private val host: CanvasOverlayHost,
    private val onSlotChanged: () -> Unit,
    private val onDeleteRequested: () -> Unit,
    private val onApplyLivePenParams: () -> Unit,
) {
    private val penBundle: PenBundle get() = PenBundle.getInstance()
    private var strokeWidthValues: List<Float> = emptyList()
    private var brushAdapter: BrushSettingAdapter? = null
    private var colorAdapter: ColorSettingAdapter? = null
    private var textureAdapter: TextureSettingAdapter? = null

    init {
        binding.widthSlider.useDirectEinkRefresh = false
        binding.brushList.setHasFixedSize(true)
        binding.brushList.itemAnimator = null
        binding.colorList.setHasFixedSize(true)
        binding.colorList.itemAnimator = null
        binding.textureList.itemAnimator = null

        binding.minus.setOnClickListener {
            updateStrokeWidth(getClickStrokeWidth(false, penBundle.currentStrokeWidth))
        }
        binding.plus.setOnClickListener {
            updateStrokeWidth(getClickStrokeWidth(true, penBundle.currentStrokeWidth))
        }
        binding.btnLineSolid.setOnClickListener { setDashedEnabled(false) }
        binding.btnLineDashed.setOnClickListener { setDashedEnabled(true) }
        binding.btnDeletePen.setOnClickListener { onDeleteRequested() }
        binding.widthSlider.setOnProgressChangeListener(object : TaperedWidthSliderView.OnProgressChangeListener {
            override fun onProgressChanged(progress: Int, fromUser: Boolean) {
                if (fromUser && progress in strokeWidthValues.indices) {
                    updateStrokeWidth(strokeWidthValues[progress])
                }
            }
        })
        // Pre-bind adapters immediately at onCreate so initial View layout populates all icons &
        // swatches before the very first tap (zero blank-card race!).
        bindCurrentPenState(canDelete = true)
    }

    fun bindCurrentPenState(canDelete: Boolean) {
        binding.btnDeletePen.visibility = if (canDelete) View.VISIBLE else View.INVISIBLE

        val shapeTypes = ShapeType.values().toList()
        val selectedType = ShapeType.find(penBundle.currentShapeType)
        if (brushAdapter == null) {
            brushAdapter = BrushSettingAdapter(shapeTypes, selectedType).also { adapter ->
                binding.brushList.layoutManager = GridLayoutManager(context, shapeTypes.size)
                binding.brushList.adapter = adapter
            }
        } else {
            brushAdapter?.setSelected(selectedType)
        }

        val colors = StrokeColor.values().toList()
        val selectedColor = StrokeColor.find(penBundle.currentStrokeColor)
        if (colorAdapter == null) {
            colorAdapter = ColorSettingAdapter(colors, selectedColor).also { adapter ->
                binding.colorList.layoutManager = GridLayoutManager(context, 6)
                binding.colorList.adapter = adapter
            }
        } else {
            colorAdapter?.setSelected(selectedColor)
        }

        syncWidthSliderRange()
        syncTextureList()
        updateStrokeWidth(penBundle.currentStrokeWidth, justInitView = true)
        updateColorDetailText(selectedColor)
        syncLineStyleToggle()
    }

    private fun setDashedEnabled(dashed: Boolean) {
        val nextTexture = ShapeTexture.withDashed(penBundle.currentTexture, dashed)
        if (nextTexture == penBundle.currentTexture) {
            syncLineStyleToggle()
            return
        }
        penBundle.currentTexture = nextTexture
        syncLineStyleToggle()
        updateHeaderText(penBundle.currentStrokeWidth)
        onApplyLivePenParams()
        onSlotChanged()
        host.requestVisualRefresh()
    }

    private fun syncLineStyleToggle() {
        val dashed = ShapeTexture.isDashed(penBundle.currentTexture)
        styleLineStylePill(binding.btnLineSolid, !dashed)
        styleLineStylePill(binding.btnLineDashed, dashed)
    }

    private fun styleLineStylePill(pill: TextView, selected: Boolean) {
        val density = context.resources.displayMetrics.density
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(if (selected) Color.BLACK else Color.WHITE)
            setStroke((1.5f * density).roundToInt().coerceAtLeast(1), Color.BLACK)
        }
        pill.background = bg
        pill.setTextColor(if (selected) Color.WHITE else Color.BLACK)
    }

    private fun syncWidthSliderRange() {
        strokeWidthValues = PenInfoUtils.getPenWidthRange(penBundle.currentShapeType)
        binding.widthSlider.setMax((strokeWidthValues.size - 1).coerceAtLeast(1))
    }

    private fun syncTextureList() {
        val textures = ShapeTexture.getShapeTextures(penBundle.currentShapeType)
        val showTexture = textures.isNotEmpty()
        binding.textureContainer.visibility = if (showTexture) View.VISIBLE else View.GONE
        if (showTexture) {
            val selected = ShapeTexture.find(penBundle.currentTexture)
            textureAdapter = TextureSettingAdapter(textures, selected).also { adapter ->
                binding.textureList.layoutManager = GridLayoutManager(context, textures.size)
                binding.textureList.adapter = adapter
            }
        }
    }

    private fun updateHeaderText(lineWidth: Float) {
        val type = ShapeType.find(penBundle.currentShapeType)
        val penName = context.getString(type.textResId)
        val dashedTag = if (ShapeTexture.isDashed(penBundle.currentTexture)) " · Dashed" else ""
        binding.txtPenHeader.text = "$penName ${PenSettingPopup.formatWidthLabel(lineWidth)}$dashedTag"
    }

    private fun updateColorDetailText(color: StrokeColor) {
        val name = context.getString(color.textResId)
        binding.txtColorDetail.text = "$name (${StrokeColor.formatHex(color.value)})"
    }

    private fun updateStrokeWidth(rawWidth: Float, justInitView: Boolean = false) {
        val lineWidth = PenInfoUtils.roundToStep(rawWidth)
        binding.width.text = PenSettingPopup.formatWidthLabel(lineWidth)
        updateHeaderText(lineWidth)
        binding.widthSlider.setProgress(findNearestWidthIndex(lineWidth))
        if (!justInitView) {
            penBundle.currentStrokeWidth = lineWidth
            penBundle.savePenLineWidth(penBundle.currentShapeType, lineWidth)
            onApplyLivePenParams()
            onSlotChanged()
            host.requestVisualRefresh()
        }
    }

    private fun findNearestWidthIndex(width: Float): Int {
        if (strokeWidthValues.isEmpty()) return 0
        var bestIdx = 0
        var bestDiff = Float.MAX_VALUE
        for (i in strokeWidthValues.indices) {
            val diff = abs(strokeWidthValues[i] - width)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun getClickStrokeWidth(plusClick: Boolean, currentWidth: Float): Float {
        val style = penBundle.currentShapeType
        val gap = PenInfoUtils.getStrokeWidthGap(style, plusClick, currentWidth)
        val next = PenInfoUtils.roundToStep(if (plusClick) currentWidth + gap else currentWidth - gap)
        return if (plusClick) {
            minOf(next, PenInfoUtils.getMaxStrokeWidth(style))
        } else {
            maxOf(next, PenInfoUtils.getMinStrokeWidth(style))
        }
    }

    private inner class BrushSettingAdapter(
        private val options: List<ShapeType>,
        private var selected: ShapeType,
    ) : RecyclerView.Adapter<BrushSettingAdapter.VH>() {

        fun setSelected(next: ShapeType) {
            selected = next
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val item = ItemPenTypeIconBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(item)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = options[position]
            val isSelected = item == selected
            holder.binding.penTypeIcon.setImageResource(item.iconResId)
            holder.binding.penTypeIcon.contentDescription = context.getString(item.textResId)
            holder.binding.penTypeDot.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            holder.itemView.setOnClickListener {
                selected = item
                notifyDataSetChanged()
                penBundle.currentShapeType = item.value
                syncWidthSliderRange()
                syncTextureList()
                val nextW = PenInfoUtils.getShapeDefaultStrokeWidth(item.value)
                penBundle.currentStrokeWidth = nextW
                penBundle.savePenLineWidth(item.value, nextW)
                updateStrokeWidth(nextW, justInitView = true)
                onApplyLivePenParams()
                onSlotChanged()
                host.performLocalRelayoutNow()
                host.requestVisualRefresh()
            }
        }

        override fun getItemCount(): Int = options.size

        inner class VH(val binding: ItemPenTypeIconBinding) : RecyclerView.ViewHolder(binding.root)
    }

    private inner class ColorSettingAdapter(
        private val options: List<StrokeColor>,
        private var selected: StrokeColor,
    ) : RecyclerView.Adapter<ColorSettingAdapter.VH>() {

        fun setSelected(next: StrokeColor) {
            selected = next
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val item = ItemColorSwatchBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(item)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = options[position]
            val isSelected = item == selected
            val density = context.resources.displayMetrics.density
            val circle = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(item.value)
                setStroke(((if (isSelected) 2.2f else 1.3f) * density).roundToInt().coerceAtLeast(1), Color.BLACK)
            }
            holder.binding.swatchCircle.background = circle
            holder.binding.swatchLabel.setText(item.textResId)
            holder.binding.swatchLabel.setTextColor(
                ContextCompat.getColor(context, if (isSelected) R.color.black else R.color.eink_muted),
            )
            holder.binding.swatchLabel.setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
            holder.binding.swatchDot.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            holder.itemView.setOnClickListener {
                selected = item
                updateColorDetailText(selected)
                penBundle.currentStrokeColor = selected.value
                notifyDataSetChanged()
                onApplyLivePenParams()
                onSlotChanged()
                host.requestVisualRefresh()
            }
        }

        override fun getItemCount(): Int = options.size

        inner class VH(val binding: ItemColorSwatchBinding) : RecyclerView.ViewHolder(binding.root)
    }

    private inner class TextureSettingAdapter(
        private val options: List<ShapeTexture>,
        private var selected: ShapeTexture,
    ) : RecyclerView.Adapter<TextureSettingAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val item = LayoutBrushItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(item)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = options[position]
            holder.binding.icon.visibility = View.GONE
            holder.binding.title.setText(item.textureTextResId)
            holder.binding.radio.isChecked = item == selected
            holder.itemView.setOnClickListener {
                selected = item
                val updatedTexture = ShapeTexture.withDashed(
                    selected.texture,
                    ShapeTexture.isDashed(penBundle.currentTexture),
                )
                penBundle.currentTexture = updatedTexture
                notifyDataSetChanged()
                onApplyLivePenParams()
                onSlotChanged()
                host.requestVisualRefresh()
            }
        }

        override fun getItemCount(): Int = options.size

        inner class VH(val binding: LayoutBrushItemBinding) : RecyclerView.ViewHolder(binding.root)
    }
}

/**
 * Drives the in-canvas Eraser Settings card inside [CanvasOverlayHost] with ZERO `PopupWindow`,
 * ZERO `leaveScribbleMode`, ZERO `PEN_PAUSE(3)`, and ZERO full-screen E-Ink refreshes!
 */
class InlineEraseSettingsController(
    private val context: Context,
    private val binding: LayoutEraseSettingPopBinding,
    private val host: CanvasOverlayHost,
    private val onEraserChanged: () -> Unit,
) {
    private val penBundle: PenBundle get() = PenBundle.getInstance()
    private val eraseWidthPercents: List<Int> = EraseUnits.getEraseWidthPercentRange(EraseTypes.ERASER_MOVE)
    private var currentEraseType: Int = EraseTypes.ERASER_STROKE
    private var eraseTypeAdapter: EraseTypeAdapter? = null

    init {
        binding.eraseTypeList.setHasFixedSize(true)
        binding.eraseTypeList.itemAnimator = null
        binding.widthSeekBar.max = (eraseWidthPercents.size - 1).coerceAtLeast(0)
        binding.widthSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && progress in eraseWidthPercents.indices) {
                    updateEraseWidth(eraseWidthPercents[progress])
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        binding.minus.setOnClickListener { updateEraseWidth(getClickEraseWidthPercent(false)) }
        binding.plus.setOnClickListener { updateEraseWidth(getClickEraseWidthPercent(true)) }
        bindTrackCheckListener()
        bindCurrentEraseState()
    }

    fun bindCurrentEraseState() {
        currentEraseType = penBundle.currentEraseType
        val options = EraseType.values().toList()
        val selected = EraseType.fromValue(currentEraseType)
        if (eraseTypeAdapter == null) {
            eraseTypeAdapter = EraseTypeAdapter(options, selected).also { adapter ->
                binding.eraseTypeList.layoutManager = GridLayoutManager(context, options.size)
                binding.eraseTypeList.adapter = adapter
            }
        } else {
            eraseTypeAdapter?.setSelected(selected)
        }
        val percent = EraseUnits.widthToPercentage(
            penBundle.getEraseWidth(EraseTypes.ERASER_MOVE),
            EraseTypes.ERASER_MOVE,
        )
        updateEraseWidthUi(percent)
        updateEraseTypeUi(currentEraseType)
    }

    private fun bindTrackCheckListener() {
        binding.trackCheck.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            penBundle.setDisplayEraseTrack(currentEraseType, isChecked)
            onEraserChanged()
            host.requestVisualRefresh()
        }
    }

    private fun syncTrackCheck(eraseType: Int) {
        binding.trackCheck.setOnCheckedChangeListener(null)
        binding.trackCheck.isChecked = penBundle.isDisplayEraseTrack(eraseType)
        bindTrackCheckListener()
        binding.trackCheck.text = buildTrackCheckLabel(eraseType)
    }

    private fun buildTrackCheckLabel(eraseType: Int): CharSequence {
        val labelRes = when (eraseType) {
            EraseTypes.ERASER_MOVE -> R.string.erase_track_move
            EraseTypes.ERASER_AREA -> R.string.erase_track_area
            else -> R.string.erase_track_stroke
        }
        return if (EraseTypes.isMoveOrStrokeErase(eraseType) && !EraserTrackHelper.supportsMoveStrokeSfTrack()) {
            ResManager.getString(labelRes) + ResManager.getString(R.string.erase_track_app_layer_hint)
        } else {
            ResManager.getString(labelRes)
        }
    }

    private fun updateEraseTypeUi(eraseType: Int) {
        currentEraseType = eraseType
        binding.widthContainer.visibility = if (eraseType == EraseTypes.ERASER_MOVE) View.VISIBLE else View.GONE
        syncTrackCheck(eraseType)
    }

    private fun updateEraseWidth(percent: Int) {
        val width = EraseUnits.widthFromPercentage(percent)
        penBundle.setEraseWidth(EraseTypes.ERASER_MOVE, width)
        updateEraseWidthUi(percent)
        onEraserChanged()
        host.requestVisualRefresh()
    }

    private fun updateEraseWidthUi(percent: Int) {
        val width = EraseUnits.widthFromPercentage(percent)
        binding.eraserWidth.text = EraseUnits.formatWidthMm(width, EraseTypes.ERASER_MOVE)
        if (eraseWidthPercents.isNotEmpty()) {
            val idx = eraseWidthPercents.indexOf(percent).takeIf { it >= 0 }
                ?: eraseWidthPercents.indices.minByOrNull { abs(eraseWidthPercents[it] - percent) }
                ?: 0
            binding.widthSeekBar.progress = idx
        }
    }

    private fun getClickEraseWidthPercent(plus: Boolean): Int {
        val currentPercent = EraseUnits.widthToPercentage(
            penBundle.getEraseWidth(EraseTypes.ERASER_MOVE),
            EraseTypes.ERASER_MOVE,
        )
        val delta = EraseUnits.getEraseWidthIncrement()
        val next = if (plus) currentPercent + delta else currentPercent - delta
        return next.coerceIn(
            EraseUnits.getMinEraseWidthPercent(EraseTypes.ERASER_MOVE),
            EraseUnits.getMaxEraseWidthPercent(EraseTypes.ERASER_MOVE),
        )
    }

    private inner class EraseTypeAdapter(
        private val options: List<EraseType>,
        private var selected: EraseType,
    ) : RecyclerView.Adapter<EraseTypeAdapter.VH>() {

        fun setSelected(next: EraseType) {
            selected = next
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val item = LayoutBrushItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(item)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val type = options[position]
            holder.binding.icon.visibility = View.GONE
            holder.binding.title.setText(type.nameResId)
            holder.binding.radio.isChecked = type == selected
            holder.itemView.setOnClickListener {
                selected = type
                notifyDataSetChanged()
                penBundle.selectEraseType(type.value)
                updateEraseTypeUi(type.value)
                onEraserChanged()
                host.performLocalRelayoutNow()
                host.requestVisualRefresh()
            }
        }

        override fun getItemCount(): Int = options.size

        inner class VH(val binding: LayoutBrushItemBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
