// The file operations this app asks for as the shell.
//
// The point of every one of these is the uid they run under: a user service started by Shizuku
// runs as the adb shell, so `open` hands back a real descriptor the app could not have opened
// itself - Android/data, Android/obb, /system, /proc - and the descriptor is seekable, which a
// pipe from a `cat` would not be.
//
// A listing comes back through a pipe, because a call's reply is held to the 1 MB that a process has for all of its binder
// calls together, and a folder of a few thousand files is past it. The pipe is a reliable one: an error on this side is
// an error on the reader's.
//
// Anything that can be built out of these (copy, zip) belongs in the app, where the progress and
// the conflict handling are; what cannot be built out of them - reaching a file this uid may not
// reach - is what is here. A search could be, at the price of a call for every folder.
package moe.shizuku.manager.files;

import android.os.ParcelFileDescriptor;

interface IPrivilegedFiles {

    /** Opens [path] for reading or writing, as the shell. */
    ParcelFileDescriptor open(String path, int mode);

    /** Runs [command] under `sh -c` and returns its combined output. */
    String exec(String command);

    /** Whether anything is at [path]. */
    boolean exists(String path);

    /** Creates [path] and any parent it is missing. */
    boolean mkdir(String path);

    /**
     * Moves [from] to [to] within one filesystem, which is instant where a copy would not be.
     *
     * Nothing is done recursively: a rename that would cross a filesystem fails here, and the
     * caller falls back to copying - which is the only place the difference is visible, and the
     * reason this returns whether it worked rather than throwing.
     */
    boolean rename(String from, String to);

    /** Removes [path], and everything under it when [recursive] is set. */
    boolean delete(String path, boolean recursive);

    /**
     * One record per entry of the directory [path], separated by newlines.
     *
     * A record is `name \t d|f \t size \t modified`, with backslash, tab and newline in the name
     * escaped as `\\`, `\t` and `\n` - the tab being what keeps a name with a tab in it from
     * forging a field. Names come first so that everything after the third tab is the name.
     */
    ParcelFileDescriptor list(String path);

    /**
     * Rich directory listing backed by `android.system.Os` syscalls (`lstat`, `readlink`, `getxattr`).
     *
     * Each record is `nameB64 \t kind \t mode \t uid \t gid \t size \t mtimeMs \t targetB64 \t selinuxB64 \t targetKind`,
     * capped at [maxEntries]. A trailing `#TRUNCATED` line signals more entries exist. A folder that cannot be read is
     * refused rather than shown as an empty one.
     */
    ParcelFileDescriptor listRich(String path, int maxEntries);

    /**
     * Files under [root] with [text] in their name, as they are found: `folderB64 \t` and a record of [listRich].
     *
     * Empty lines keep the pipe busy, so that closing it ends the search. A last `#TRUNCATED` line says that there are
     * more. This app's own data is left out.
     */
    ParcelFileDescriptor search(String root, String text, boolean showHidden);

    /** Where [path] leads, or null when that cannot be told: the app itself cannot look into every folder. */
    String realPath(String path);

    /** Single-entry `lstat` record in the same format as [listRich], or null when absent/unreadable. */
    String statRich(String path);

    /** Atomically creates an empty regular file at [path]. */
    boolean createFile(String path);

    /** Applies POSIX permission bits [mode] (0..07777) to [path]. */
    boolean chmod(String path, int mode);

    /** Applies [uid] and [gid] ownership to [path] without following symlinks (`lchown`). */
    boolean chown(String path, int uid, int gid);

    /** Stops the service. Unbinding alone only drops the connection, not the process. */
    void destroy();

    /** Who it runs as, which the server that started it decided. */
    int uid();

    /**
     * Gives [path] the owner, the mode and the label of [like], whose place it is about to take. False where there is
     * nothing to give. Last, as the calls are numbered in order.
     */
    boolean becomeLike(String path, String like);
}
