package android.view;

import android.graphics.Point;
import android.os.IInterface;
import android.os.RemoteException;

public interface IWindowManager extends IInterface {
    void getInitialDisplaySize(int displayId, Point size) throws RemoteException;
}
