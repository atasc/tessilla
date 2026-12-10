# Bug: il dialog modale di conferma "replace/skip" congela l'intero desktop

## Per Claude Code

Questo è un brief per indagare e correggere un bug confermato sul campo. Leggi tutto,
riproduci, poi correggi. **Non** limitarti alla prima ipotesi: verifica la causa prima
di toccare il codice.

## Sintomo osservato (reale, non teorico)

Durante un upload di file via SFTP, un file esisteva già a destinazione. Tessilla ha
mostrato il dialog di conferma **Replace / Skip / Cancel**. Nell'istante in cui il dialog
è apparso, **tutto il desktop Linux si è bloccato**: il mouse si muoveva ma nessuna
finestra (di Tessilla o di altre app) rispondeva più a click o tastiera.

Ambiente: Zorin/Cinnamon, window manager **muffin**, X11 (non Wayland), sessione LightDM.
La finestra principale di Tessilla era **massimizzata**. Il dialog era una finestra
transient della principale.

## Come è stato recuperato (serve anche per i test)

Il desktop era bloccato ma il server X e il WM rispondevano ancora ai messaggi EWMH
(cioè `wmctrl` funzionava via SSH). La diagnosi via SSH:

```bash
export DISPLAY=:0; export XAUTHORITY=/home/<utente>/.Xauthority
wmctrl -l                      # elenca le finestre: due "Tessilla", una è il dialog
xprop -id <id_dialog> WM_TRANSIENT_FOR _NET_WM_STATE _NET_WM_WINDOW_TYPE
# il dialog risultava: transient della main, _NET_WM_STATE_FOCUSED, 419x191
wmctrl -i -c <id_dialog>       # chiude solo il dialog -> il grab si rilascia -> desktop libero
```

Chiudendo **solo** la finestra del dialog il desktop si è sbloccato immediatamente,
senza uccidere Tessilla. Questo conferma che **il freeze era un input-grab (puntatore +
tastiera) tenuto dalla finestra del dialog modale e non rilasciato**, non un crash di
Cinnamon né di X (entrambi rispondevano).

## Dove nel codice

Catena verificata:

- `ui/FilesPane.java` -> `upload(...)` -> `request(...)` (worker thread per l'I/O SSH)
  -> la callback di successo `startUpload(...)` viene rimessa sul **FX Application Thread**
  tramite `answer(...)` -> `Platform.runLater(...)` (riga ~1200). **Il threading qui è
  corretto.**
- `startUpload(...)` chiama `conflict(...)` -> `dialogs.askConflict(...)`
  (`FilesPane.java:1096`).
- `UploadCheck.waitForUser()` chiama solo `pause(...)`: **non** blocca il FX thread.
- `ui/WindowFileDialogs.java` -> `askConflict(...)` -> `ask(String, ButtonType...)`
  (righe ~272-298). Qui sta il nodo:

```java
private Optional<ButtonType> ask(String text, ButtonType... choices) {
    var cancel = new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
    var alert = new Alert(Alert.AlertType.CONFIRMATION, text, choices); // default: APPLICATION_MODAL
    alert.getButtonTypes().add(cancel);
    alert.initOwner(owner.get());          // owner = () -> current().stage()  (TessillaApp.java:174)
    themes.install(alert.getDialogPane().getScene());
    alert.setTitle("Tessilla");
    alert.setHeaderText(null);
    alert.setResizable(true);
    ...
    return alert.showAndWait();            // event loop annidato + grab X11 del modale
}
```

Lo stesso schema (`Alert` + `initOwner(owner.get())` + `showAndWait()`) è in `ask(...)`
usato anche da `confirm(...)`, e analogo in `TessillaApp.java` (righe ~817-822 e ~908-916).
La correzione va fatta in modo che valga per **tutti** i dialoghi modali, non solo per
`askConflict`.

## Causa probabile (da confermare)

Un `Alert` JavaFX è `APPLICATION_MODAL` di default e `showAndWait()` apre un nested event
loop. Su Linux/X11 con muffin il modale acquisisce un grab di puntatore+tastiera. Il
freeze dell'intero desktop (non solo delle finestre dell'app) + il mancato rilascio del
grab indicano che il grab è rimasto appeso. Ipotesi concrete da verificare, in ordine:

1. **owner nullo o non valido.** `owner.get()` == `current().stage()`. Se in quel momento
   ritorna `null`, oppure uno `Stage` non `isShowing()`, o uno `Stage` diverso da quello
   realmente a fuoco (il commento dice "which changes when a terminal moves to another
   one"), `initOwner` riceve un owner inadatto. Un modale APPLICATION_MODAL senza owner
   valido può prendere un grab globale e comportarsi in modo errato sotto muffin.
   -> Logga `owner.get()`, il suo `isShowing()` e se è la finestra a fuoco, al momento
   della chiamata in cui si riproduce il freeze.
2. **Owner massimizzato.** La main era massimizzata quando è apparso il dialog. Verifica
   se il freeze si riproduce solo con la finestra massimizzata.
3. **Modalità/grab.** Valuta se `WINDOW_MODAL` con owner valido evita il grab globale, o
   se serve forzare focus/toFront del dialog alla comparsa.

Non dare per scontata la (1): **riproduci e conferma** quale delle tre è vera prima di
correggere.

## Riproduzione

1. Avvia Tessilla su una sessione X11/Cinnamon (muffin), **finestra massimizzata**.
2. Connettiti a un host, apri il pannello file, naviga in una cartella.
3. Carica (drag&drop o pulsante) un file che **esiste già** a destinazione, così da far
   apparire il dialog Replace/Skip/Cancel.
4. Osserva se il desktop si congela. Tieni pronto un terminale/SSH esterno per recuperare
   con `wmctrl -i -c <id_dialog>` (vedi sopra) così non devi riavviare la sessione.

Se non si riproduce subito, prova: dialog su monitor diverso da quello dell'owner; owner
massimizzato; aprire il dialog mentre un terminale è appena stato spostato di finestra
(per colpire il caso "owner cambiato" del commento).

## Linee guida per il fix

- Rendi robusta la scelta dell'owner: una sola helper centrale che restituisca uno
  `Stage` **non null e `isShowing()`** (fallback a una finestra visibile dell'app), usata
  da tutti i dialoghi modali (`WindowFileDialogs.ask/form`, `TessillaApp` alert/confirm).
- Garantisci sempre il rilascio del grab: il dialog deve potersi chiudere e cedere
  l'input anche in caso di eccezione nel nested loop (`showAndWait` in try/finally dove
  opportuno) e deve ricevere focus alla comparsa (`setOnShown` -> `toFront()` +
  `requestFocus()` sul pulsante di default, che è `Cancel`, la risposta sicura).
- Valuta `initModality(Modality.WINDOW_MODAL)` con owner valido se conferma che evita il
  grab dell'intero desktop su muffin, mantenendo il comportamento modale rispetto alla
  finestra di Tessilla.
- Mantieni il contratto esistente: la risposta sicura (Cancel) resta il default; Replace
  e Skip invariati; nessun cambio al flusso dei trasferimenti.

## Verifica dopo il fix

- I test esistenti devono passare: in particolare `files/TransferTest`,
  `ui/FilesPaneTest`, più la suite dialoghi (`WindowFileDialogs`). Esegui l'intera suite.
- Ripeti la riproduzione manuale del punto precedente: alla comparsa del dialog il resto
  del desktop deve restare utilizzabile e, alla chiusura del dialog (qualunque pulsante),
  l'input deve tornare normale senza residui di grab.
- Regressione: prova anche gli altri dialoghi modali (conferma eliminazione file,
  `confirm(...)`, alert di errore di `TessillaApp`) sulla stessa sessione Cinnamon.

## Aggiornamento 2026-12-07 — l'Alert nudo NON riproduce il freeze

Testato un reproducer minimale standalone (un `Alert` JavaFX `APPLICATION_MODAL` mostrato
con `showAndWait()`) sullo stesso ambiente (Mint 22.3, Cinnamon 6.6.9, muffin 6.6.3, X11,
OpenJFX 27.0.1.1), con rilevatore oggettivo di grab (python-xlib, validato con controllo
positivo). Varianti provate: owner massimizzato/non, `APPLICATION_MODAL`/`WINDOW_MODAL`/
`NONE`, con/senza owner, pipeline software, GTK2, 3° monitor. **In nessun caso** il dialog
ha preso un grab X: desktop sempre libero (`FROZEN=no`). Strumenti in `/home/andreat/freeze-mre/`.

Quindi `APPLICATION_MODAL` di JavaFX è applicato a livello di toolkit (blocca solo le
finestre dell'app), **non** via grab X di server: da solo non può congelare il desktop.
Nell'incidente reale il grab c'era ed era della finestra del dialog. Riorienta l'indagine:

1. **Drag-and-drop da app esterna (XDND).** Il freeze è avvenuto copiando file. Un gesto
   DnD tiene un `XGrabPointer`. Ipotesi: se il dialog apre `showAndWait` mentre il grab è
   ancora attivo, il grab non si chiude → desktop bloccato. **Testato in forma sintetica e
   NON riprodotto** (vedi `modal-grab-freeze-upstream-report.md`): con sorgente JavaFX
   (anche cross-processo) il drop completa e JavaFX invia `XdndFinished` prima del modale,
   rilasciando il grab. Resta però non testato il caso con **sorgente esterna reale** (Nemo,
   WinSCP) che potrebbe attendere `XdndFinished` prima di rilasciare: se il thread FX è
   bloccato in `showAndWait` dentro il drop handler, quell'`XdndFinished` non parte mai.
   Nel codice `startUpload` è deferito via `Platform.runLater` (dopo il drop): verifica che
   sia davvero così su tutti i percorsi di drop — è il punto che discrimina l'ipotesi.
2. **Identità dell'owner al momento della chiamata.** `current().stage()` potrebbe
   restituire uno stage popup/menu (i popup JavaFX usano grab X) o non quello atteso.
   Logga owner, `isShowing()` e focus quando si riproduce.
3. Tema/stylesheet o stato multi-finestra specifici (meno probabile da solo).

## Nota

Il recupero manuale descritto sopra NON va trasformato in una "soluzione": è solo per
sopravvivere ai test. La correzione sta nel non lasciare mai un grab modale appeso.
