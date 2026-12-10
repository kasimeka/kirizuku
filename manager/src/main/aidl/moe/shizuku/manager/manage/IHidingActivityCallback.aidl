package moe.shizuku.manager.manage;

interface IHidingActivityCallback {
    // Synchronous (not oneway): blocks ActivityTaskManagerService.activityStarting
    // until settings are hidden, before the target app executes Application.onCreate.
    void onListedActivityStarting(String packageName);

    // An app's process gained or lost its foreground activities; oneway, like the
    // process observer it comes from.
    oneway void onForegroundActivitiesChanged(int uid);
}
