package android.app;

import android.content.ComponentName;
import java.util.List;

public class ActivityTaskManager {
    public static final int RESIZE_MODE_SYSTEM = 0;

    public static ActivityTaskManager getInstance() { throw new RuntimeException("Stub!"); }
    public static IActivityTaskManager getService() { throw new RuntimeException("Stub!"); }
    public List<ActivityManager.RunningTaskInfo> getTasks(int maxNum) { throw new RuntimeException("Stub!"); }

    public static class RootTaskInfo {
        public int taskId;
        public ComponentName topActivity;
        public ComponentName baseActivity;
    }
}
