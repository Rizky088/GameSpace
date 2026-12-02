package com.android.internal.graphics.drawable;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

public final class BackgroundBlurDrawable extends Drawable {
    public void setBlurRadius(int blurRadius) { throw new RuntimeException("Stub!"); }
    public void setCornerRadius(float cornerRadius) { throw new RuntimeException("Stub!"); }
    @Override public void draw(Canvas canvas) { throw new RuntimeException("Stub!"); }
    @Override public void setAlpha(int alpha) { throw new RuntimeException("Stub!"); }
    @Override public void setColorFilter(ColorFilter colorFilter) { throw new RuntimeException("Stub!"); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
