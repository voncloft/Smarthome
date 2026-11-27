package com.voncloft.lights;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;

/** Visual HSV picker. Colors are only sent to a light when the dialog is applied. */
final class ColorPickerView extends LinearLayout {
  final float[] hsv = new float[3];
  final ColorPlane plane;
  final TextView preview;
  final SeekBar[] sliders = new SeekBar[3];
  final TextView[] labels = new TextView[3];
  boolean updating;

  ColorPickerView(Context context, int initial) {
    super(context);
    setOrientation(VERTICAL);
    setPadding(dp(20), dp(8), dp(20), dp(12));
    Color.colorToHSV(initial | 0xff000000, hsv);
    preview = new TextView(context);
    preview.setText("Selected color");
    preview.setGravity(Gravity.CENTER);
    preview.setTextSize(16);
    addView(preview, new LayoutParams(-1, dp(44)));
    plane = new ColorPlane(context);
    addView(plane, new LayoutParams(-1, dp(190)));
    String[] names = {"Hue", "Saturation", "Color brightness"};
    for (int i = 0; i < sliders.length; i++) {
      final int component = i;
      labels[i] = new TextView(context);
      labels[i].setText(names[i]);
      labels[i].setTextColor(MainActivity.MUTED);
      addView(labels[i]);
      SeekBar slider = new SeekBar(context);
      slider.setMax(i == 0 ? 3600 : 1000);
      slider.setContentDescription(names[i]);
      sliders[i] = slider;
      addView(slider, new LayoutParams(-1, dp(44)));
      slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
        public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
          if (updating)
            return;
          hsv[component] = component == 0 ? value / 10f : value / 1000f;
          update();
        }
        public void onStartTrackingTouch(SeekBar s) {}
        public void onStopTrackingTouch(SeekBar s) {}
      });
    }
    GradientDrawable spectrum = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
        new int[] {Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA,
            Color.RED});
    spectrum.setCornerRadius(dp(4));
    spectrum.setSize(dp(260), dp(8));
    sliders[0].setProgressTintList(null);
    sliders[0].setProgressDrawable(spectrum);
    LinearLayout presets = new LinearLayout(context);
    presets.setGravity(Gravity.CENTER);
    addView(presets, new LayoutParams(-1, dp(52)));
    int[] colors = {Color.WHITE, Color.RED, 0xffff9900, Color.GREEN, Color.BLUE, Color.MAGENTA};
    String[] colorNames = {"White", "Red", "Orange", "Green", "Blue", "Magenta"};
    for (int i = 0; i < colors.length; i++) {
      final int color = colors[i];
      Button button = new Button(context);
      button.setText("●");
      button.setTextSize(28);
      button.setTextColor(color);
      button.setPadding(0, 0, 0, 0);
      button.setMinWidth(0);
      button.setMinimumWidth(0);
      button.setContentDescription(colorNames[i]);
      button.setOnClickListener(v -> setColor(color));
      presets.addView(button, new LayoutParams(0, dp(52), 1));
    }
    update();
  }

  int dp(float value) {
    return (int) (value * getResources().getDisplayMetrics().density + .5f);
  }

  int selectedColor() {
    return Color.HSVToColor(hsv);
  }

  void setColor(int color) {
    Color.colorToHSV(color | 0xff000000, hsv);
    update();
  }

  void update() {
    updating = true;
    sliders[0].setProgress(Math.round(hsv[0] * 10));
    sliders[1].setProgress(Math.round(hsv[1] * 1000));
    sliders[2].setProgress(Math.round(hsv[2] * 1000));
    labels[1].setText("Saturation · " + Math.round(hsv[1] * 100) + "%");
    labels[2].setText("Color brightness · " + Math.round(hsv[2] * 100) + "%");
    int color = selectedColor();
    GradientDrawable background = new GradientDrawable();
    background.setColor(color);
    background.setCornerRadius(dp(8));
    background.setStroke(dp(1), MainActivity.MUTED);
    preview.setBackground(background);
    int lightness = Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114;
    preview.setTextColor(lightness > 150000 ? Color.BLACK : Color.WHITE);
    plane.invalidate();
    updating = false;
  }

  final class ColorPlane extends View {
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    boolean dragging;

    ColorPlane(Context context) {
      super(context);
      setContentDescription("Color area. Drag to choose a shade, or use the sliders below.");
    }

    RectF area() {
      int inset = dp(12);
      return new RectF(inset, inset, Math.max(inset + 1, getWidth() - inset),
          Math.max(inset + 1, getHeight() - inset));
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      RectF area = area();
      paint.setStyle(Paint.Style.FILL);
      paint.setShader(new LinearGradient(area.left, area.top, area.right, area.top, Color.WHITE,
          Color.HSVToColor(new float[] {hsv[0], 1, 1}), Shader.TileMode.CLAMP));
      canvas.drawRoundRect(area, dp(6), dp(6), paint);
      paint.setShader(new LinearGradient(area.left, area.top, area.left, area.bottom,
          Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP));
      canvas.drawRoundRect(area, dp(6), dp(6), paint);
      paint.setShader(null);
      float x = area.left + hsv[1] * area.width();
      float y = area.top + (1 - hsv[2]) * area.height();
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(dp(4));
      paint.setColor(Color.BLACK);
      canvas.drawCircle(x, y, dp(8), paint);
      paint.setStrokeWidth(dp(2));
      paint.setColor(Color.WHITE);
      canvas.drawCircle(x, y, dp(8), paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN) {
        dragging = true;
        getParent().requestDisallowInterceptTouchEvent(true);
      }
      if (!dragging)
        return false;
      if (action != MotionEvent.ACTION_CANCEL) {
        RectF area = area();
        hsv[1] = Math.max(0, Math.min(1, (event.getX() - area.left) / area.width()));
        hsv[2] = 1 - Math.max(0, Math.min(1, (event.getY() - area.top) / area.height()));
        update();
      }
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        dragging = false;
        getParent().requestDisallowInterceptTouchEvent(false);
        if (action == MotionEvent.ACTION_UP)
          performClick();
      }
      return true;
    }

    @Override
    public boolean performClick() {
      super.performClick();
      return true;
    }
  }
}
