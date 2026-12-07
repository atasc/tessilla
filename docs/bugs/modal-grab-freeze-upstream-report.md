# A JavaFX modal dialog freezes the whole Cinnamon/muffin desktop until its window is destroyed

Reproduction report, ready to be filed upstream (OpenJFX and Cinnamon/muffin). It is
written to be reproducible **without Tessera**: a ~40-line standalone JavaFX program
triggers it.

## Summary

On X11 with the Cinnamon window manager (muffin), when a JavaFX application shows a
standard `Alert` (an `APPLICATION_MODAL` dialog) with `showAndWait()` from a **maximized**
owner window, the dialog acquires an X11 pointer+keyboard grab and **the entire desktop
stops responding to input**: the pointer still moves, but no window — not the JavaFX app,
not any other application, not the panel — reacts to clicks or keystrokes. The grab is
never released. The only way out is to destroy the dialog window from outside the session
(e.g. `wmctrl -c` over SSH), after which input returns to normal immediately.

This is a desktop-wide input lock caused by a single client's modal dialog. A compositor
should arguably confine or time-bound such a grab; a toolkit should arguably not leave the
grab dangling. Filing against both projects so each can assess its layer.

## Environment

| Component        | Version                                   |
|------------------|-------------------------------------------|
| OS               | Linux Mint 22.3 (Ubuntu 24.04 base)       |
| Desktop          | Cinnamon 6.6.9                            |
| Window manager   | muffin 6.6.3                             |
| Session          | X11 (Xorg), LightDM                       |
| Xorg server      | xserver-xorg-core 2:21.1.12-1ubuntu1.9    |
| JavaFX / OpenJFX | 27.0.1.1 (modules on module path)         |
| JDK              | Oracle JDK 27.0.1.0.2 (2026-10-21)        |
| GPU / driver     | AMD Radeon RX 550 (Lexa PRO), amdgpu/Mesa |
| JavaFX GL backend| default (GTK3, ES2 pipeline)              |

Not yet tested: Wayland session, other WMs (mutter/GNOME, KWin), software pipeline
(`-Dprim.order=sw`), GTK2 backend. See "Open questions" below.

## Minimal reproducible example

No Tessera, no SSH, no file transfer. A plain JavaFX app with a maximized primary stage
and one button that opens a confirmation `Alert`.

`FreezeMre.java`:

```java
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

/**
 * Run on an X11 Cinnamon (muffin) session:
 *   java --module-path $PATH_TO_JAVAFX_LIB --add-modules javafx.controls FreezeMre.java
 * Click the button. The Alert appears and the whole desktop stops reacting to input.
 */
public class FreezeMre extends Application {
    @Override
    public void start(Stage stage) {
        var button = new Button("Show modal confirmation");
        button.setOnAction(e -> {
            var alert = new Alert(Alert.AlertType.CONFIRMATION, "Replace the existing file?",
                    ButtonType.YES, ButtonType.NO, ButtonType.CANCEL);
            alert.initOwner(stage);           // owner is the maximized primary stage
            alert.setResizable(true);
            alert.showAndWait();              // APPLICATION_MODAL + nested event loop + X11 grab
        });
        stage.setScene(new Scene(new StackPane(button), 1000, 700));
        stage.setMaximized(true);             // the maximized owner appears to matter
        stage.setTitle("FreezeMre");
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
```

### Steps

1. Log into an **X11 Cinnamon** session (muffin as WM). Confirm it is X11, not Wayland
   (`echo $XDG_SESSION_TYPE` should be `x11`).
2. Run the MRE:
   ```bash
   java --module-path /path/to/javafx-sdk-27/lib --add-modules javafx.controls FreezeMre.java
   ```
3. Click **"Show modal confirmation"**.
4. Observe: the `Alert` is shown, then all input to the whole desktop stops. The mouse
   pointer still moves; nothing responds to clicks or keys, including the alert's own
   buttons in the reported case, the Cinnamon panel, and other applications.

### Recovery (keep a second machine / SSH session ready)

The X server and muffin still answer EWMH requests, so from another machine over SSH:

```bash
export DISPLAY=:0
export XAUTHORITY=/home/<user>/.Xauthority
wmctrl -l                                   # find the dialog window (transient, small, FOCUSED)
xprop -id <dialog_id> WM_TRANSIENT_FOR _NET_WM_STATE   # confirm it is the modal dialog
wmctrl -i -c <dialog_id>                    # close ONLY the dialog window
```

Destroying the dialog window releases the grab and the desktop becomes usable again
immediately, without killing the JavaFX process. This was confirmed on the real case that
prompted this report.

## Actual vs expected

- **Actual:** an `APPLICATION_MODAL` JavaFX dialog grabs pointer+keyboard X-wide; the grab
  is never released; the whole desktop is input-locked until the dialog window is
  externally destroyed.
- **Expected:** a modal dialog blocks only its own application's windows; the rest of the
  desktop (panel, other apps) stays usable; closing the dialog by any means releases all
  input grabs.

## Analysis / where it likely lives

- The X server and muffin are **not** crashed: they keep servicing EWMH `wmctrl`/`xprop`
  requests throughout the freeze. So this is not an Xorg hang.
- The frozen state is an **active input grab** owned by the dialog window: destroying that
  one window (not the app) frees input instantly. That is the fingerprint of a client-held
  `XGrabPointer`/`XGrabKeyboard` (or GTK `gtk_grab`) that outlives the moment it should.
- JavaFX modal dialogs on the GTK3/X11 backend use a grab + a nested event loop
  (`showAndWait`). Something in the interaction with muffin prevents the grab from being
  scoped to the app or from being released. The **maximized owner** seems to be a factor
  (needs confirmation via the "Open questions" matrix).

## Open questions to pin down before/while filing

Fill these in by re-running the MRE with one variable changed at a time; they will be the
first things the maintainers ask:

1. Does it still freeze if the owner stage is **not** maximized (`setMaximized(false)`)?
2. Does it freeze with `Modality.WINDOW_MODAL` instead of the Alert default
   (`alert.initModality(Modality.WINDOW_MODAL)`)?
3. Does it freeze with **no owner** (`initOwner(null)`) vs a valid owner?
4. Does it reproduce on a **Wayland** Cinnamon session? On **mutter/GNOME** or **KWin**
   (to isolate muffin)?
5. Does it reproduce with the **software** pipeline (`-Dprim.order=sw`) or GTK2
   (`-Djdk.gtk.version=2`)?
6. Does it reproduce with **OpenJFX from Maven/Gradle** (as the app ships) and with the
   **standalone OpenJFX SDK** (to rule out packaging)?
7. Multi-monitor: does the dialog landing on a different monitor than the owner change it?

## Filing

### OpenJFX (openjdk/jfx)

- Tracker: https://bugreport.java.com (JBS) or the GitHub mirror https://github.com/openjdk/jfx
- Title: *"X11/Cinnamon: APPLICATION_MODAL Alert from a maximized owner acquires an
  X-wide input grab that is never released (whole desktop frozen)"*
- Attach: this MRE, the environment table, and the answers to the Open questions matrix
  (especially WINDOW_MODAL vs APPLICATION_MODAL, maximized vs not, Wayland vs X11, muffin
  vs mutter). Emphasize that destroying the dialog window via `wmctrl -c` releases the
  grab — proving it is a dangling toolkit/X grab, not an Xorg hang.

### Cinnamon / muffin (linuxmint)

- Tracker: https://github.com/linuxmint/muffin/issues (and/or
  https://github.com/linuxmint/cinnamon/issues)
- Title: *"muffin lets a single client's modal dialog grab lock the entire desktop with
  no way to recover from within the session"*
- Angle for this project: even if the toolkit requests the grab, muffin offers no
  in-session escape (no way to force-close the grabbing window, no grab timeout/break);
  the user must use another machine. Ask whether muffin can scope/break a client grab, or
  provide a keybinding to kill the focused/grabbing window. Reference the OpenJFX issue
  once filed and cross-link.

## Notes

- The external `wmctrl -c` recovery is a **survival trick for testing**, not a fix.
- This report was derived from a real incident: a file-overwrite confirmation dialog in a
  JavaFX app (Tessera) froze the Mint/Cinnamon desktop; see
  `docs/bugs/modal-grab-desktop-freeze.md` in this repo for the app-side investigation and
  the application-level fix.
