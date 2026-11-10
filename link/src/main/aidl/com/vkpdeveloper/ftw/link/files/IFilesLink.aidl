package com.vkpdeveloper.ftw.link.files;

// The phone's shared storage, for the `files.*` messages of
// docs/companion-protocol.md. Paths are absolute and must sit under one of
// roots(); anything else is refused. Entries are JSON:
// {name, path, dir, size, modified, mime?}. Failures throw
// IllegalStateException("<code>:<plain words>"), see FilesError.
// Add new methods at the end only, so an older Link keeps working.
interface IFilesLink {
    // True while Android grants CalmOS Link All files access.
    boolean ready();
    // {"roots":[{path, name, free, total}]}, Internal storage first.
    String roots();
    // {"path", "total", "entries":[...]}: up to 500 entries from offset, sorted by name.
    String list(String path, int offset);
    String stat(String path);
    ParcelFileDescriptor openRead(String path);
    // A new empty file in folder; a taken name becomes "name (1).ext". Its entry.
    String create(String folder, String name);
    ParcelFileDescriptor openWrite(String path);
    // Lets the gallery and other apps see a file written through openWrite.
    void written(String path);
    // The new folder's entry; FilesError.BUSY if the name is taken.
    String mkdir(String folder, String name);
    // The renamed entry; FilesError.BUSY if the name is taken.
    String rename(String path, String name);
    // How many were removed. Folders go with everything in them.
    int delete(in String[] paths);
}
