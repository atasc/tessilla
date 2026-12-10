package app.tessilla.ssh;

/** How to authenticate on a host. */
public enum AuthMethod {
    /** Agent, key, keyboard-interactive and password, limited to what the server accepts. */
    AUTO,
    AGENT,
    KEY,
    KEYBOARD_INTERACTIVE,
    PASSWORD
}
