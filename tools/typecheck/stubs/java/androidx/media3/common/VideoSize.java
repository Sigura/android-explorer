package androidx.media3.common;
public final class VideoSize {
  public static final VideoSize UNKNOWN = null;
  public final int width;
  public final int height;
  public final float pixelWidthHeightRatio;
  public VideoSize(int width, int height) { this(width, height, 1f); }
  public VideoSize(int width, int height, float pixelWidthHeightRatio) {
    this.width = width; this.height = height; this.pixelWidthHeightRatio = pixelWidthHeightRatio;
  }
}
