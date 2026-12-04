/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.glide.isolated;

import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Parcelable;

public final class BitmapDecodeResult implements Parcelable {
  public final int width;
  public final int height;
  public final int rowBytes;
  public final int byteCount;
  public final String mimeType;
  public final ParcelFileDescriptor pixels;

  public BitmapDecodeResult(int width, int height, int rowBytes, int byteCount, String mimeType, ParcelFileDescriptor pixels) {
    this.width = width;
    this.height = height;
    this.rowBytes = rowBytes;
    this.byteCount = byteCount;
    this.mimeType = mimeType;
    this.pixels = pixels;
  }

  private BitmapDecodeResult(Parcel in) {
    width = in.readInt();
    height = in.readInt();
    rowBytes = in.readInt();
    byteCount = in.readInt();
    mimeType = in.readString();
    pixels = in.readTypedObject(ParcelFileDescriptor.CREATOR);
  }

  @Override
  public void writeToParcel(Parcel out, int flags) {
    out.writeInt(width);
    out.writeInt(height);
    out.writeInt(rowBytes);
    out.writeInt(byteCount);
    out.writeString(mimeType);
    out.writeTypedObject(pixels, flags);
  }

  @Override
  public int describeContents() {
    return Parcelable.CONTENTS_FILE_DESCRIPTOR;
  }

  public static final Parcelable.Creator<BitmapDecodeResult> CREATOR = new Parcelable.Creator<BitmapDecodeResult>() {
    @Override
    public BitmapDecodeResult createFromParcel(Parcel in) {
      return new BitmapDecodeResult(in);
    }

    @Override
    public BitmapDecodeResult[] newArray(int size) {
      return new BitmapDecodeResult[size];
    }
  };
}
