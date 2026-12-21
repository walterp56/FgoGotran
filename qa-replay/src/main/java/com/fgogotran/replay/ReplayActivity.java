package com.fgogotran.replay;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.ImageView;
import java.io.InputStream;

/** Displays only original images. No labels, translations, OCR or network. */
public final class ReplayActivity extends Activity {
    private ImageView image;
    private int[] sequence;
    private int position;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        getWindow().setAttributes(params);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setOnClickListener(v -> { if (position + 1 < sequence.length) show(++position); });
        setContentView(image);
        load(getIntent());
    }

    @Override protected void onNewIntent(Intent value) {
        super.onNewIntent(value);
        load(value);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) {
            WindowInsetsController bars = getWindow().getInsetsController();
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsets.Type.systemBars());
        }
    }

    private void load(Intent intent) {
        sequence = intent.getIntArrayExtra("frames");
        if (sequence == null || sequence.length == 0) sequence = new int[]{0};
        position = 0;
        show(0);
    }

    private void show(int index) {
        int frame = sequence[index];
        try (InputStream input = getAssets().open("frames/" + frame + ".img")) {
            Bitmap b = BitmapFactory.decodeStream(input);
            if (b == null) throw new IllegalArgumentException("Invalid image");
            b.setDensity(Bitmap.DENSITY_NONE);
            image.setImageBitmap(b);
            image.postOnAnimation(() -> image.postOnAnimation(() -> {
                if (sequence[position] == frame) android.util.Log.i("FgoQaFrame", "display " + frame);
            }));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Missing replay frame " + frame, e);
        }
    }
}
