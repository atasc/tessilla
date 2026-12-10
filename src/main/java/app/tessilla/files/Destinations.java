package app.tessilla.files;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.Set;

import static app.tessilla.i18n.Texts.tr;

/** Decides where to move or duplicate remote files, before anything changes. */
public final class Destinations {

    private Destinations() {
    }

    /**
     * Returns the new path of each file. Several files need a folder; a single one can also get
     * another name. Fails if something exists, or if a folder would end up inside itself.
     *
     * @param folder for paths that are not absolute
     * @param typed  a folder or, for a single file, its new path
     */
    public static SequencedMap<RemoteFile, String> find(RemoteFiles remote, List<RemoteFile> files, String folder,
                                                        String typed) throws IOException {
        if (typed.isEmpty() || typed.indexOf('\0') >= 0) {
            throw new FilesException(tr("destinations.invalid"));
        }
        var path = typed.startsWith("/") ? typed : RemoteFiles.join(folder, typed);
        boolean intoFolder = files.size() > 1 || path.endsWith("/");
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (!intoFolder) {
            intoFolder = remote.find(path).filter(RemoteFile::folder).isPresent();
        }
        var result = new LinkedHashMap<RemoteFile, String>();
        var parent = remote.resolve(intoFolder ? path : RemoteFiles.parentOf(path));
        // Some servers also resolve a path that does not exist.
        if (!parent.equals("/") && remote.find(parent).filter(RemoteFile::folder).isEmpty()) {
            throw new FilesException(tr("destinations.noFolder", RemoteFile.visible(parent)));
        }
        for (var file : files) {
            var name = intoFolder ? file.name() : path.substring(path.lastIndexOf('/') + 1);
            result.put(file, RemoteFiles.join(parent, RemoteFile.checkName(name)));
        }
        for (var entry : result.entrySet()) {
            var source = entry.getKey();
            if (!source.link() && entry.getValue().startsWith(source.path() + "/")) {
                throw new FilesException(tr("destinations.insideItself", source.label()));
            }
        }
        var existing = remote.findExisting(parent,
                result.values().stream().map(target -> target.substring(target.lastIndexOf('/') + 1)).toList());
        if (!existing.isEmpty()) {
            throw new FilesException(tr("destinations.exists",
                    RemoteFile.visible(RemoteFiles.join(parent, existing.getFirst()))));
        }
        return result;
    }

    /** A free name for a copy, like {@code nota (copia).txt}. */
    public static String copyName(String name, Set<String> taken) {
        // The dot of a hidden file does not start an extension.
        int dot = name.lastIndexOf('.');
        var start = dot > 0 ? name.substring(0, dot) : name;
        var end = dot > 0 ? name.substring(dot) : "";
        var copy = tr("destinations.copy", start, end);
        for (int i = 2; taken.contains(copy); i++) {
            copy = tr("destinations.numberedCopy", start, i, end);
        }
        return copy;
    }
}
