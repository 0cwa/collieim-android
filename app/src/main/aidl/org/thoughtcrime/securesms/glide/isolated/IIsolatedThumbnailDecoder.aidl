package org.thoughtcrime.securesms.glide.isolated;

import android.os.ParcelFileDescriptor;
import org.thoughtcrime.securesms.glide.isolated.BitmapDecodeResult;

interface IIsolatedThumbnailDecoder {
  BitmapDecodeResult decode(in ParcelFileDescriptor input, int maxWidth, int maxHeight, String advertisedContentType);
}
