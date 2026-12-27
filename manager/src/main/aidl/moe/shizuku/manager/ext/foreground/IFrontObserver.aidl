package moe.shizuku.manager.ext.foreground;

import moe.shizuku.manager.ext.foreground.IFrontCallback;

interface IFrontObserver {
    boolean start(IFrontCallback callback) = 1;
    void destroy() = 16777114;
}
