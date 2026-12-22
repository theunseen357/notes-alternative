package com.inkcraft.onyx.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.inkcraft.onyx.R;
import com.inkcraft.onyx.databinding.ItemColorSwatchBinding;
import com.inkcraft.onyx.databinding.ItemPenTypeIconBinding;
import com.inkcraft.onyx.databinding.LayoutBrushItemBinding;
import com.inkcraft.onyx.databinding.LayoutPenSettingPopBinding;
import com.inkcraft.onyx.pen.PenBundle;
import com.inkcraft.onyx.pen.action.StrokeColorChangeAction;
import com.inkcraft.onyx.pen.action.StrokeStyleChangeAction;
import com.inkcraft.onyx.pen.action.StrokeWidthChangeAction;
import com.inkcraft.onyx.pen.data.ShapeTexture;
import com.inkcraft.onyx.pen.data.ShapeType;
import com.inkcraft.onyx.pen.data.StrokeColor;
import com.inkcraft.onyx.pen.util.PenInfoUtils;
import com.onyx.android.sdk.api.device.epd.EpdController;
import com.onyx.android.sdk.api.device.epd.UpdateMode;
import com.onyx.android.sdk.utils.CollectionUtils;
import com.onyx.android.sdk.utils.ViewUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Boox-inspired crisp monochrome Pen Settings Popup:
 *  - Header with active pen name + width & direct trash icon to delete pen slot.
 *  - 5 pen type icons in a clean row with selection dot underneath.
 *  - Line Width section with [ < ] value [ > ] (0.05 mm steps) and tapered black wedge slider.
 *  - 2x8 circular color grid (monochrome grays + vibrant highlighter colors) with labels underneath.
 */
public class PenSettingPopup extends BasePopup {
    private LayoutPenSettingPopBinding binding;
    private List<Float> strokeWidthValues;
    @Nullable
    private Runnable onChanged;
    @Nullable
    private Runnable onDeletePen;

    public PenSettingPopup(Context context) {
        super(context);
        initPopupWindow();
    }

    public PenSettingPopup setOnChanged(@Nullable Runnable onChanged) {
        this.onChanged = onChanged;
        return this;
    }

    public PenSettingPopup setOnDeletePen(boolean canDelete, @Nullable Runnable onDeletePen) {
        this.onDeletePen = onDeletePen;
        if (binding != null) {
            binding.btnDeletePen.setVisibility(canDelete && onDeletePen != null ? View.VISIBLE : View.GONE);
        }
        return this;
    }

    @Override
    public void showAsDropDown(View anchor, int xoff, int yoff, int gravity) {
        super.showAsDropDown(anchor, xoff, yoff, gravity);
        onShow();
    }

    @Override
    public void showAtLocation(View parent, int gravity, int x, int y) {
        super.showAtLocation(parent, gravity, x, y);
        onShow();
    }

    private void onShow() {
        updateStrokeWidth(getCurrentStrokeWidth(), true);
        updateColorDetailText(StrokeColor.find(getCurrentStrokeColor()));
        syncLineStyleToggle();
        refreshPopupOnEink();
    }

    private void initPopupWindow() {
        binding = LayoutPenSettingPopBinding.inflate(LayoutInflater.from(context));
        setContentView(binding.getRoot());

        int maxW = (int) (context.getResources().getDisplayMetrics().widthPixels * 0.94f);
        int desiredW = context.getResources().getDimensionPixelSize(R.dimen.pen_popup_size);
        setWidth(Math.min(desiredW, maxW));
        setHeight(WindowManager.LayoutParams.WRAP_CONTENT);
        setFocusable(false);
        setTouchable(true);
        setOutsideTouchable(true);
        setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        initBrushList();
        initColorList();
        initTextureList();
        initListener();
        initWidthSlider();
        syncLineStyleToggle();
    }

    private void initListener() {
        binding.minus.setOnClickListener(v -> {
            float width = getClickStrokeWidth(false, getCurrentStrokeWidth());
            updateStrokeWidth(width);
        });
        binding.plus.setOnClickListener(v -> {
            float width = getClickStrokeWidth(true, getCurrentStrokeWidth());
            updateStrokeWidth(width);
        });
        binding.btnLineSolid.setOnClickListener(v -> setDashedEnabled(false));
        binding.btnLineDashed.setOnClickListener(v -> setDashedEnabled(true));
        binding.btnDeletePen.setOnClickListener(v -> {
            dismiss();
            if (onDeletePen != null) {
                onDeletePen.run();
            }
        });
    }

    private void setDashedEnabled(boolean dashed) {
        int nextTexture = ShapeTexture.withDashed(getCurrentTexture(), dashed);
        if (nextTexture == getCurrentTexture()) {
            syncLineStyleToggle();
            return;
        }
        PenBundle.getInstance().setCurrentTexture(nextTexture);
        new StrokeStyleChangeAction(getCurrentShapeType(), nextTexture).execute();
        syncLineStyleToggle();
        updateHeaderText(getCurrentStrokeWidth());
        notifyChanged();
        refreshPopupOnEink();
    }

    private void syncLineStyleToggle() {
        if (binding == null) {
            return;
        }
        boolean dashed = ShapeTexture.isDashed(getCurrentTexture());
        styleLineStylePill(binding.btnLineSolid, !dashed);
        styleLineStylePill(binding.btnLineDashed, dashed);
    }

    private void styleLineStylePill(android.widget.TextView pill, boolean selected) {
        float density = context.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(16f * density);
        bg.setColor(selected ? Color.BLACK : Color.WHITE);
        bg.setStroke(Math.max(1, Math.round(1.5f * density)), Color.BLACK);
        pill.setBackground(bg);
        pill.setTextColor(selected ? Color.WHITE : Color.BLACK);
    }

    private void initWidthSlider() {
        strokeWidthValues = PenInfoUtils.getPenWidthRange(getCurrentShapeType());
        binding.widthSlider.setMax(Math.max(1, strokeWidthValues.size() - 1));
        binding.widthSlider.setOnProgressChangeListener((progress, fromUser) -> {
            if (fromUser && strokeWidthValues != null && progress >= 0 && progress < strokeWidthValues.size()) {
                updateStrokeWidth(strokeWidthValues.get(progress));
            }
        });
    }

    private void initBrushList() {
        BrushSettingAdapter adapter = new BrushSettingAdapter(
                Arrays.asList(ShapeType.values()),
                ShapeType.find(getCurrentShapeType()));
        binding.brushList.setLayoutManager(new GridLayoutManager(context, adapter.options.size()));
        binding.brushList.setAdapter(adapter);
    }

    private void initColorList() {
        StrokeColor current = StrokeColor.find(getCurrentStrokeColor());
        updateColorDetailText(current);
        ColorSettingAdapter adapter = new ColorSettingAdapter(
                Arrays.asList(StrokeColor.values()),
                current);
        binding.colorList.setLayoutManager(new GridLayoutManager(context, 6));
        binding.colorList.setAdapter(adapter);
    }

    private void initTextureList() {
        List<ShapeTexture> textures = ShapeTexture.getShapeTextures(getCurrentShapeType());
        boolean showTexture = CollectionUtils.isNonBlank(textures);
        ViewUtils.setViewVisibleOrGone(binding.textureContainer, showTexture);
        if (showTexture) {
            TextureSettingAdapter adapter = new TextureSettingAdapter(
                    textures,
                    ShapeTexture.find(getCurrentTexture()));
            binding.textureList.setLayoutManager(new GridLayoutManager(context, adapter.options.size()));
            binding.textureList.setAdapter(adapter);
        }
    }

    private void updateHeaderText(float lineWidth) {
        ShapeType type = ShapeType.find(getCurrentShapeType());
        String penName = context.getString(type.getTextResId());
        String dashedTag = ShapeTexture.isDashed(getCurrentTexture()) ? " · Dashed" : "";
        binding.txtPenHeader.setText(penName + " " + formatWidthLabel(lineWidth) + dashedTag);
    }

    private void updateColorDetailText(StrokeColor color) {
        String name = context.getString(color.getTextResId());
        binding.txtColorDetail.setText(name + " (" + StrokeColor.formatHex(color.getValue()) + ")");
    }

    private void updateStrokeWidth(final float width) {
        updateStrokeWidth(width, false);
    }

    private void updateStrokeWidth(final float rawWidth, boolean justInitView) {
        float lineWidth = PenInfoUtils.roundToStep(rawWidth);
        String label = formatWidthLabel(lineWidth);
        binding.width.setText(label);
        updateHeaderText(lineWidth);
        int idx = findNearestWidthIndex(lineWidth);
        binding.widthSlider.setProgress(idx);
        if (!justInitView) {
            PenBundle.getInstance().setCurrentStrokeWidth(lineWidth);
            PenBundle.getInstance().savePenLineWidth(getCurrentShapeType(), lineWidth);
            new StrokeWidthChangeAction(getCurrentShapeType(), lineWidth).execute();
            notifyChanged();
            refreshPopupOnEink();
        }
    }

    private void refreshPopupOnEink() {
        if (binding != null) {
            try {
                EpdController.invalidate(binding.getRoot(), UpdateMode.HAND_WRITING_REPAINT_MODE);
            } catch (Throwable ignored) {
            }
        }
    }

    public static String formatWidthLabel(float lineWidth) {
        float rounded = PenInfoUtils.roundToStep(lineWidth);
        int hundredths = Math.round(rounded * 100f);
        if (hundredths % 100 == 0) {
            return String.format(Locale.US, "%.0fmm", rounded);
        } else if (hundredths % 10 == 0) {
            return String.format(Locale.US, "%.1fmm", rounded);
        } else {
            return String.format(Locale.US, "%.2fmm", rounded);
        }
    }

    public static String formatCompactWidth(float lineWidth) {
        float rounded = PenInfoUtils.roundToStep(lineWidth);
        int hundredths = Math.round(rounded * 100f);
        if (hundredths % 100 == 0) {
            return String.format(Locale.US, "%.0f", rounded);
        } else if (hundredths % 10 == 0) {
            return String.format(Locale.US, "%.1f", rounded);
        } else {
            return String.format(Locale.US, "%.2f", rounded);
        }
    }

    private int findNearestWidthIndex(float width) {
        if (strokeWidthValues == null || strokeWidthValues.isEmpty()) {
            return 0;
        }
        int bestIdx = 0;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < strokeWidthValues.size(); i++) {
            float diff = Math.abs(strokeWidthValues.get(i) - width);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private float getClickStrokeWidth(boolean plusClick, float currentStrokeWidth) {
        int style = getCurrentShapeType();
        float gap = PenInfoUtils.getStrokeWidthGap(style, plusClick, currentStrokeWidth);
        float next = plusClick ? (currentStrokeWidth + gap) : (currentStrokeWidth - gap);
        next = PenInfoUtils.roundToStep(next);
        if (plusClick) {
            return Math.min(next, PenInfoUtils.getMaxStrokeWidth(style));
        } else {
            return Math.max(next, PenInfoUtils.getMinStrokeWidth(style));
        }
    }

    private void notifyChanged() {
        if (onChanged != null) {
            onChanged.run();
        }
    }

    private float getCurrentStrokeWidth() {
        return PenBundle.getInstance().getCurrentStrokeWidth();
    }

    private int getCurrentShapeType() {
        return PenBundle.getInstance().getCurrentShapeType();
    }

    private int getCurrentStrokeColor() {
        return PenBundle.getInstance().getCurrentStrokeColor();
    }

    private int getCurrentTexture() {
        return PenBundle.getInstance().getCurrentTexture();
    }

    private class BrushSettingAdapter extends RecyclerView.Adapter<BrushSettingAdapter.VH> {
        private final List<ShapeType> options;
        private ShapeType selected;

        BrushSettingAdapter(List<ShapeType> options, ShapeType selected) {
            this.options = options;
            this.selected = selected;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemPenTypeIconBinding item = ItemPenTypeIconBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new VH(item);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            ShapeType item = options.get(position);
            boolean isSelected = (item == selected);
            holder.binding.penTypeIcon.setImageResource(item.getIconResId());
            holder.binding.penTypeIcon.setContentDescription(context.getString(item.getTextResId()));
            holder.binding.penTypeDot.setVisibility(isSelected ? View.VISIBLE : View.INVISIBLE);
            holder.itemView.setOnClickListener(v -> {
                selected = item;
                notifyDataSetChanged();
                PenBundle.getInstance().setCurrentShapeType(selected.getValue());
                new StrokeStyleChangeAction(selected.getValue(), PenBundle.getInstance().getCurrentTexture())
                        .build()
                        .subscribe(action -> {
                            initWidthSlider();
                            initTextureList();
                            updateStrokeWidth(PenInfoUtils.getShapeDefaultStrokeWidth(item.getValue()));
                        }, Throwable::printStackTrace);
            });
        }

        @Override
        public int getItemCount() {
            return options.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final ItemPenTypeIconBinding binding;

            VH(ItemPenTypeIconBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }

    private class ColorSettingAdapter extends RecyclerView.Adapter<ColorSettingAdapter.VH> {
        private final List<StrokeColor> options;
        private StrokeColor selected;

        ColorSettingAdapter(List<StrokeColor> options, StrokeColor selected) {
            this.options = options;
            this.selected = selected;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemColorSwatchBinding item = ItemColorSwatchBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new VH(item);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            StrokeColor item = options.get(position);
            boolean isSelected = (item == selected);
            float density = context.getResources().getDisplayMetrics().density;

            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(item.getValue());
            circle.setStroke(
                    Math.max(1, Math.round((isSelected ? 2.2f : 1.3f) * density)),
                    Color.BLACK);
            holder.binding.swatchCircle.setBackground(circle);

            holder.binding.swatchLabel.setText(item.getTextResId());
            holder.binding.swatchLabel.setTextColor(
                    ContextCompat.getColor(context, isSelected ? R.color.black : R.color.eink_muted));
            holder.binding.swatchLabel.setTypeface(null, isSelected ? Typeface.BOLD : Typeface.NORMAL);
            holder.binding.swatchDot.setVisibility(isSelected ? View.VISIBLE : View.INVISIBLE);

            holder.itemView.setOnClickListener(v -> {
                selected = item;
                updateColorDetailText(selected);
                PenBundle.getInstance().setCurrentStrokeColor(selected.getValue());
                new StrokeColorChangeAction(selected.getValue()).execute();
                notifyDataSetChanged();
                notifyChanged();
                refreshPopupOnEink();
            });
        }

        @Override
        public int getItemCount() {
            return options.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final ItemColorSwatchBinding binding;

            VH(ItemColorSwatchBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }

    private class TextureSettingAdapter extends RecyclerView.Adapter<TextureSettingAdapter.VH> {
        private final List<ShapeTexture> options;
        private ShapeTexture selected;

        TextureSettingAdapter(List<ShapeTexture> options, ShapeTexture selected) {
            this.options = options;
            this.selected = selected;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutBrushItemBinding item = LayoutBrushItemBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new VH(item);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            ShapeTexture item = options.get(position);
            holder.binding.icon.setVisibility(View.GONE);
            holder.binding.title.setText(item.getTextureTextResId());
            holder.binding.radio.setChecked(item == selected);
            holder.itemView.setOnClickListener(v -> {
                selected = item;
                int updatedTexture = ShapeTexture.withDashed(
                        selected.getTexture(),
                        ShapeTexture.isDashed(getCurrentTexture()));
                PenBundle.getInstance().setCurrentTexture(updatedTexture);
                notifyDataSetChanged();
                new StrokeStyleChangeAction(PenBundle.getInstance().getCurrentShapeType(), updatedTexture).execute();
                notifyChanged();
                refreshPopupOnEink();
            });
        }

        @Override
        public int getItemCount() {
            return options.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final LayoutBrushItemBinding binding;

            VH(LayoutBrushItemBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
