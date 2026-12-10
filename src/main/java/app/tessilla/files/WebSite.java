package app.tessilla.files;

import java.net.URI;

import static app.tessilla.i18n.Texts.tr;

/**
 * Where a web server publishes the files of a folder.
 *
 * @param folder  absolute path on the server
 * @param address URL of that folder
 */
public record WebSite(String folder, String address) {

    /** Checks what the user typed. The message of its exception explains what is wrong. */
    public static WebSite parse(String folder, String address) {
        folder = folder.strip();
        address = address.strip();
        if (!folder.startsWith("/")) {
            throw new IllegalArgumentException(tr("webSite.notAbsolute"));
        }
        try {
            var url = URI.create(address);
            // With a user or a password, the URL would give them to whoever receives it.
            if (!("http".equals(url.getScheme()) || "https".equals(url.getScheme())) || url.getHost() == null
                    || url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(tr("webSite.invalidAddress"), e);
        }
        return new WebSite(withoutSlash(folder), withoutSlash(address));
    }

    public String url(RemoteFile file) throws FilesException {
        if (!file.path().startsWith(folder + "/")) {
            throw new FilesException(tr("webSite.outside", RemoteFile.visible(file.path())));
        }
        return address + FileNames.encodePath(file.path().substring(folder.length())) + (file.folder() ? "/" : "");
    }

    private static String withoutSlash(String text) {
        return text.replaceFirst("/+$", "");
    }
}
