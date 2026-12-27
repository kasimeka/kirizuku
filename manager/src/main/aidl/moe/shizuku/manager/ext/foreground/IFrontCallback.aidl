package moe.shizuku.manager.ext.foreground;

oneway interface IFrontCallback {
    // An app's process gained or lost its foreground activities; which app is in front has to be read.
    void onMaybeChanged();
}
