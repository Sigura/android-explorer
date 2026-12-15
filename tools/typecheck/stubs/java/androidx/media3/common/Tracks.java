package androidx.media3.common;
import java.util.List;
/** Stub of media3 1.6 Tracks: only what the app uses. */
public final class Tracks {
  public static final class Group {
    public final int length = 0;
    public int getType() { return 0; }
    public boolean isSelected() { return false; }
    public boolean isTrackSelected(int trackIndex) { return false; }
    public Format getTrackFormat(int trackIndex) { return null; }
  }
  public List<Group> getGroups() { return null; }
}
