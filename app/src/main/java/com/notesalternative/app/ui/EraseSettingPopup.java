package com.notesalternative.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.SeekBar;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.notesalternative.app.R;
import com.notesalternative.app.databinding.LayoutBrushItemBinding;
import com.notesalternative.app.databinding.LayoutEraseSettingPopBinding;
import com.notesalternative.app.pen.PenBundle;
import com.notesalternative.app.pen.erase.data.EraseType;
import com.notesalternative.app.pen.erase.data.EraseTypes;
import com.notesalternative.app.pen.erase.util.EraseUnits;
import com.notesalternative.app.pen.erase.util.EraserTrackHelper;
import com.onyx.android.sdk.utils.ResManager;
import com.onyx.android.sdk.utils.ViewUtils;

import java.util.Arrays;
import java.util.List;

/**
 * ViewBinding port of OnyxPenDemo's EraseSettingPop.
 */
public class EraseSettingPopup extends BasePopup {

    private LayoutEraseSettingPopBinding binding;
    private List<Integer> eraseWidthPercents;
    private PenBundle penBundle;
    private Runnable onChanged;
    private int currentEraseType = EraseTypes.ERASER_STROKE;

    public EraseSettingPopup(Context context) {
        super(context);
        initPopupWindow();
    }

    public EraseSettingPopup setPenBundle(PenBundle penBundle) {
        this.penBundle = penBundle;
        return this;
    }

    public EraseSettingPopup setOnChanged(Runnable onChanged) {
        this.onChanged = onChanged;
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
        if (binding.eraseTypeList.getAdapter() == null) {
            initEraseTypeList();
        }
        currentEraseType = requirePenBundle().getCurrentEraseType();
        int percent = EraseUnits.widthToPercentage(
                requirePenBundle().getEraseWidth(EraseTypes.ERASER_MOVE), EraseTypes.ERASER_MOVE);
        updateEraseWidthUi(percent);
        updateEraseTypeUi(currentEraseType);
    }

    private void initPopupWindow() {
        binding = LayoutEraseSettingPopBinding.inflate(LayoutInflater.from(context));
        setContentView(binding.getRoot());
        setWidth(ResManager.getDimens(R.dimen.pen_popup_size));
        setHeight(WindowManager.LayoutParams.WRAP_CONTENT);
        setFocusable(false);
        setOutsideTouchable(true);
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(Color.WHITE);
        drawable.setStroke(2, Color.BLACK);
        drawable.setCornerRadius(8f);
        setBackgroundDrawable(drawable);

        eraseWidthPercents = EraseUnits.getEraseWidthPercentRange(EraseTypes.ERASER_MOVE);
        initSeekBar();
        initListener();
        initTrackCheck();
    }

    private void initTrackCheck() {
        binding.trackCheck.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!buttonView.isPressed()) {
                return;
            }
            requirePenBundle().setDisplayEraseTrack(currentEraseType, isChecked);
            notifyChanged();
        });
    }

    private void syncTrackCheck(int eraseType) {
        binding.trackCheck.setOnCheckedChangeListener(null);
        binding.trackCheck.setChecked(requirePenBundle().isDisplayEraseTrack(eraseType));
        initTrackCheck();
        binding.trackCheck.setText(buildTrackCheckLabel(eraseType));
    }

    private CharSequence buildTrackCheckLabel(int eraseType) {
        @StringRes int labelRes;
        switch (eraseType) {
            case EraseTypes.ERASER_MOVE:
                labelRes = R.string.erase_track_move;
                break;
            case EraseTypes.ERASER_AREA:
                labelRes = R.string.erase_track_area;
                break;
            default:
                labelRes = R.string.erase_track_stroke;
                break;
        }
        if (EraseTypes.isMoveOrStrokeErase(eraseType)
                && !EraserTrackHelper.supportsMoveStrokeSfTrack()) {
            return ResManager.getString(labelRes) + ResManager.getString(R.string.erase_track_app_layer_hint);
        }
        return ResManager.getString(labelRes);
    }

    private void updateEraseTypeUi(int eraseType) {
        currentEraseType = eraseType;
        ViewUtils.setViewVisibleOrGone(binding.widthContainer, eraseType == EraseTypes.ERASER_MOVE);
        syncTrackCheck(eraseType);
    }

    private void initEraseTypeList() {
        EraseType selected = EraseType.fromValue(requirePenBundle().getCurrentEraseType());
        EraseTypeAdapter adapter = new EraseTypeAdapter(Arrays.asList(EraseType.values()), selected);
        binding.eraseTypeList.setLayoutManager(new GridLayoutManager(context, adapter.options.size()));
        binding.eraseTypeList.setAdapter(adapter);
    }

    private void initSeekBar() {
        binding.widthSeekBar.setMax(Math.max(0, eraseWidthPercents.size() - 1));
        binding.widthSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || eraseWidthPercents == null || eraseWidthPercents.isEmpty()) {
                    return;
                }
                updateEraseWidth(eraseWidthPercents.get(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
    }

    private void initListener() {
        binding.minus.setOnClickListener(v -> updateEraseWidth(getClickEraseWidthPercent(false)));
        binding.plus.setOnClickListener(v -> updateEraseWidth(getClickEraseWidthPercent(true)));
    }

    private void updateEraseWidth(int percent) {
        float width = EraseUnits.widthFromPercentage(percent);
        requirePenBundle().setEraseWidth(EraseTypes.ERASER_MOVE, width);
        updateEraseWidthUi(percent);
        notifyChanged();
    }

    private void updateEraseWidthUi(int percent) {
        float width = EraseUnits.widthFromPercentage(percent);
        binding.eraserWidth.setText(EraseUnits.formatWidthMm(width, EraseTypes.ERASER_MOVE));
        if (eraseWidthPercents != null && !eraseWidthPercents.isEmpty()) {
            int idx = eraseWidthPercents.indexOf(percent);
            if (idx < 0) {
                idx = findNearestPercentIndex(percent);
            }
            binding.widthSeekBar.setProgress(idx);
        }
    }

    private int findNearestPercentIndex(int percent) {
        int best = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < eraseWidthPercents.size(); i++) {
            int diff = Math.abs(eraseWidthPercents.get(i) - percent);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    private int getClickEraseWidthPercent(boolean plus) {
        int currentPercent = EraseUnits.widthToPercentage(
                requirePenBundle().getEraseWidth(EraseTypes.ERASER_MOVE), EraseTypes.ERASER_MOVE);
        int next = plus
                ? currentPercent + EraseUnits.getEraseWidthIncrement()
                : currentPercent - EraseUnits.getEraseWidthIncrement();
        return Math.max(
                EraseUnits.getMinEraseWidthPercent(EraseTypes.ERASER_MOVE),
                Math.min(EraseUnits.getMaxEraseWidthPercent(EraseTypes.ERASER_MOVE), next));
    }

    @NonNull
    private PenBundle requirePenBundle() {
        if (penBundle == null) {
            return PenBundle.getInstance();
        }
        return penBundle;
    }

    private void notifyChanged() {
        if (onChanged != null) {
            onChanged.run();
        }
    }

    private class EraseTypeAdapter extends RecyclerView.Adapter<EraseTypeAdapter.VH> {
        private final List<EraseType> options;
        private EraseType selected;

        EraseTypeAdapter(List<EraseType> options, EraseType selected) {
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
            EraseType type = options.get(position);
            holder.binding.icon.setVisibility(View.GONE);
            holder.binding.title.setText(type.getNameResId());
            holder.binding.radio.setChecked(type == selected);
            holder.itemView.setOnClickListener(v -> {
                selected = type;
                notifyDataSetChanged();
                requirePenBundle().selectEraseType(type.getValue());
                updateEraseTypeUi(type.getValue());
                notifyChanged();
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
