package android.app;

import android.graphics.Rect;
import android.os.Bundle;
import android.os.IInterface;
import android.os.RemoteException;

public interface IActivityTaskManager extends IInterface {
    ActivityTaskManager.RootTaskInfo getFocusedRootTaskInfo() throws RemoteException;
    void resizeTask(int taskId, Rect bounds, int resizeMode) throws RemoteException;
    int startActivityFromRecents(int taskId, Bundle options) throws RemoteException;
}
