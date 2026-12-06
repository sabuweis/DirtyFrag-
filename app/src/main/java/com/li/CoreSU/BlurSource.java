package com.li.CoreSU;

import android.graphics.Bitmap;

/** Something that can hand out a blurred copy of its own pixels. */
public interface BlurSource {
    /** Blurred snapshot, or null while the view still has no size. */
    Bitmap softBackdrop();

    /** Snapshot width divided by the real view width (0.18 for the backdrop). */
    float softScale();
}
