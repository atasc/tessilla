# Tessilla: piano di sviluppo

**Nome.** Tessilla richiama la tessera, il pezzo di un mosaico (i pannelli affiancati). Fino alla
versione 0.28 si chiamava Tessera, nome che usano già altri software: Tessilla ha il dominio
`tessilla.app`, da cui il package `app.tessilla`. Prima di una distribuzione pubblica va fatta una
verifica sul marchio.

## 1. Obiettivo della prima versione

1. Terminali locali e SSH.
2. Gestione di host e credenziali, con segreti cifrati.
3. Tab, split annidati e spostamento dei pannelli, **senza interrompere le sessioni**.

Tabby è il riferimento per le funzionalità. Tessilla è un'implementazione nuova, con architettura,
codice, aspetto e icone propri. La cartella `tabby/` serve solo da consultazione ed è esclusa da
Git. Se in futuro si riutilizzasse codice di Tabby (licenza MIT), andrebbe mantenuta la sua nota di
copyright.

Fuori dalla prima versione: X11, seriale, telnet, plugin, sincronizzazione, login script e macro. SFTP
è stato aggiunto in M6; port forwarding, riuso delle connessioni, importazione e più finestre in M7.

## 2. Cosa abbiamo imparato da Tabby

| Tema | Comportamento osservato | Scelta per Tessilla |
|---|---|---|
| Tab | Ogni tab di primo livello contiene un albero di split, anche con un solo pannello | Stesso concetto: un workspace per tab |
| Split | Contenitori orizzontali o verticali, con proporzioni normalizzate | Albero immutabile, separato dalla UI e testabile senza JavaFX |
| Spostamento | Zone di rilascio sui bordi; `Ctrl+Shift` mostra le maniglie dei pannelli | Cinque zone per pannello (quattro bordi e centro, che scambia) e rilascio sulla barra dei tab |
| Altre operazioni | Dividere un tab in più tab, riunire i tab, massimizzare, navigare per direzione | Massimizzazione e navigazione in M2; riunire e separare i tab dopo la prima versione |
| SSH | Prova più metodi di autenticazione e gestisce il successo parziale (MFA) | Stessa capacità, con l'autenticazione di Apache MINA SSHD |
| Riuso SSH | Più shell sulla stessa connessione, distinta anche per proxy e jump host | Fatto in M7: si condividono solo connessioni con percorso, accesso e porte uguali |
| Chiavi degli host | Archivio proprio, per host, porta e tipo di chiave | File `known_hosts` di OpenSSH; una chiave cambiata **blocca** la connessione |
| Vault | PBKDF2-SHA512 (100.000 iterazioni) e AES-256-CBC, senza autenticazione del contenuto | Argon2id e AES-256-GCM, che rileva le manomissioni |
| Password senza vault | Portachiavi del sistema | Opzione successiva (Secret Service) |

## 3. Librerie

Versioni lette dai repository Maven e Gradle il 30/11/2026.

| Componente | Scelta | Stato |
|---|---|---|
| JDK | Oracle JDK 27.0.1 (già installato) | Provato |
| Build | Gradle 9.9.3, Groovy DSL, tramite wrapper | Provato su JDK 27 (il Gradle 7.2 di sistema non va usato) |
| Struttura dell'app | `Application` JavaFX, servizi collegati nei costruttori, nessun framework | Provato |
| Log | SLF4J 2.0.20 con `java.util.logging` | Provato |
| Profili in JSON | Jackson 3.3.0 | Provato in M3 |
| Configurazione di Tabby (YAML) | `snakeyaml-engine` 3.2, solo in lettura | Provato in M7 |
| Test | JUnit 6.1.3 | Provato |
| UI | JavaFX 27.0.1.1 (richiede JDK 25 o successivo) | Provato su Linux/X11 |
| Emulatore | GhosttyFX 0.1.244 (MIT, motore nativo di Ghostty) | Provato in M1: spostamenti, input, `htop`, `less`, ridimensionamento. Limiti nella sezione 8 |
| PTY locale | pty4j 0.14.0 | Provato con un test automatico |
| SSH | Apache MINA SSHD 2.20.1 (la 3.0 è ancora milestone) | Provato in M3, anche con OpenSSH 9.6 e `ssh-agent` |
| Ed25519 e Argon2id | Bouncy Castle 1.87 (`bcprov`) | Ed25519 provato in M3; Argon2id in M4, con il vettore dell'RFC 9106 |
| Tema | CSS e `TerminalTheme` propri, con `ColorScheme` e `@media` di JavaFX | Temi chiaro e scuro fatti, anche per i controlli, senza AtlantaFX |

**Perché GhosttyFX.** Usa `InputStream`, `OutputStream` e `resize()`, quindi la stessa interfaccia
vale per PTY e SSH. Offre ricerca, link, temi e integrazione con la shell. È però un progetto
giovane, con versione 0.1 e pochi utilizzatori: il suo uso resta confinato nel package
`app.tessilla.terminal` e nella classe che crea le viste.

**Alternative scartate.**
- JediTermFX 1.1.0: Canvas JavaFX, ma l'ultima versione è di febbraio 2025. È il **piano B**.
- JediTerm 3.76: mantenuto, ma basato su Swing.
- TerminalFX: basato su WebView.
- sshj 0.41.2 e mwiede/jsch 2.28.8: entrambi aggiornati a ottobre 2026. MINA SSHD è la prima scelta
  perché include anche un server, utile per i test. Se la prova in M3 fallisce, sshj è il piano B.

**Perché non Quarkus.** La prima versione provata usava Quarkus 4.0.1 e quarkus-fx 0.12.0, e
funzionava. Lo abbiamo tolto perché un'app desktop senza API né database ne sfrutta poco le
funzioni, mentre aggiunge vincoli su versioni di Java e JavaFX e sulla creazione del pacchetto. Se
servirà sincronizzare i profili, Quarkus potrà stare in un server separato. `layout`, `ssh` e
`vault` restano indipendenti da qualunque framework.

**Librerie native e Gradle.** JavaFX e GhosttyFX scelgono l'artefatto nativo con profili Maven, che
Gradle non applica. `build.gradle` dichiara quindi quelli per Linux x86_64.

## 4. Java 27

JDK 27 non rende definitiva alcuna nuova funzionalità del *linguaggio*: le novità utili a noi sono
in preview. Il progetto usa `--enable-preview` in compilazione, test ed esecuzione. Le classi
compilate così funzionano **solo** con JDK 27, quindi ogni passaggio di versione richiede una
revisione. L'app distribuita dovrà includere il proprio runtime.

| Funzionalità | Stato in 27 | Uso previsto |
|---|---|---|
| Lazy Constants (JEP 531) | Terza preview | Già in `LocalTerminal` |
| Structured Concurrency (JEP 533) | Settima preview | Non usata in M3: interruzione e timeout di MINA bastano. Da valutare dove serviranno attività parallele |
| Pattern sui tipi primitivi (JEP 532) | Quinta preview | Solo dove migliora la leggibilità |
| PEM (JEP 538) | Terza preview | Solo chiavi PEM standard; quelle in formato OpenSSH le legge MINA SSHD |
| Compact Object Headers (JEP 534) | Attivo per default | Nessun codice necessario |
| Virtual thread, record, sealed, pattern matching, `_` | Definitivi | Base del codice |

Vector API (JEP 537) non porta vantaggi a questo progetto.

## 5. Architettura

**Avvio dagli editor.** IntelliJ usa i task Gradle, che aggiungono le opzioni di Java. VS Code avvia Java
da solo: `.vscode/launch.json` esegue prima il task `ideArguments`, che scrive in `build/ide/java.args`
le stesse opzioni di Gradle (`RuntimeArguments`). Usa anche le risorse preparate da Gradle, perché VS
Code non inserisce il numero di versione. I test vanno eseguiti con Gradle, che li isola dal desktop e
dalla cronologia della shell.

Un solo modulo Gradle, diviso in package. JavaFX si carica dal **module path**, la configurazione
supportata. L'app e le altre librerie restano nel classpath: GhosttyFX e pty4j non sono moduli, e
dal nome del JAR nativo di GhosttyFX non si ricava un nome di modulo valido. `jpackage` (M5) dovrà
mantenere questa separazione.

`TessillaApp` crea i servizi e li passa nei costruttori. Ogni pannello gestisce la propria sessione.

```
app.tessilla
├── layout      albero degli split e operazioni (Java puro)
├── workspace   tab, pannelli, focus, proprietà delle sessioni
├── ui          finestra, barra dei tab, pannelli, drag & drop, dialoghi
├── terminal    adattatori Terminal: LocalTerminal, SshTerminal
├── ssh         connessione, autenticazione, known_hosts, jump host
├── files       file locali e remoti, trasferimenti con SFTP e SCP
├── backup      esportazione e importazione dei dati di Tessilla
├── sync        sincronizzazione delle preferenze con WebDAV
├── mcp         server MCP per Claude e altri assistenti
├── importing   lettura di ~/.ssh/config e della configurazione di Tabby
├── profile     profili locali e SSH, gruppi, salvataggio
└── vault       cifratura, blocco e sblocco, segreti
```

### Layout

```java
sealed interface LayoutNode permits Leaf, Split {}
record Leaf(PaneId pane) implements LayoutNode {}
record Split(Axis axis, List<Child> children) implements LayoutNode {}
record Child(LayoutNode node, double weight) {}
```

- Operazioni pure: `insert`, `remove`, `swap`, `resize`, `neighbor`. Uno spostamento fra tab è una
  sola operazione che aggiorna entrambi gli alberi, oppure nessuno dei due.
- Invarianti: ogni `PaneId` compare una volta sola, la somma dei pesi è 1, ogni split ha almeno due
  figli e uno split non contiene direttamente un altro split con lo stesso asse.
- `Workspace` contiene tutti i tab ed è immutabile: ogni operazione restituisce un nuovo stato
  completo. `WorkspaceView` lo mostra e possiede i terminali, che chiude quando il loro pannello viene
  chiuso o quando si chiude la finestra.
- Ogni finestra ha il proprio `WorkspaceView`. Gli ID sono unici in tutta l'app: un tab passa a
  un'altra finestra con la stessa disposizione, e solo lì la vista del terminale cambia contenitore.
- Le viste di tutti i tab stanno in **un'unica area** (`LayoutArea`). Uno spostamento cambia solo
  posizione e visibilità: la vista non cambia contenitore e la sessione non viene toccata.
- Ogni pannello ha una piccola intestazione da trascinare, perché nell'area del terminale il mouse
  serve per la selezione e per le applicazioni.
- Il trascinamento (`DragGesture`) usa i normali eventi del mouse, non il drag & drop di sistema:
  trascinando si resta nella finestra; per passare a un'altra si usa il menu. Fino al rilascio lo stato non cambia. Anche il tab aperto
  fermandosi sulla sua intestazione è solo un'anteprima, quindi annullare non richiede ripristini.

### Interfaccia

- Tutta la UI è scritta **in Java**, senza FXML né `javafx-fxml`: tab, split e terminali cambiano
  durante l'uso, i moduli previsti sono pochi e il compilatore controlla i riferimenti.
- Ogni schermata è una classe che riceve i servizi nel costruttore. La logica (validazione,
  salvataggio) resta fuori dalle classi della UI, così si può testare senza aprire finestre.
- I campi dei moduli (etichetta, controllo, errore) usano pochi componenti comuni. Per le conferme
  semplici si usa `Alert`.
- Colori, spaziature e temi stanno nei file CSS, non nel codice. I colori dentro il terminale si
  impostano con `TerminalTheme` di GhosttyFX.
- I colori dei due temi sono tutti in `theme.css`; gli altri CSS ne usano solo i nomi. Ogni nuova
  finestra, `Alert` compresi, va passata a `Themes.install`. La scelta (Sistema, Chiaro o Scuro) si
  fa nelle impostazioni e sta in `settings.json`, nella cartella di configurazione. I terminali
  seguono il tema della finestra.
- **Limite:** ai programmi che chiedono al terminale se il tema è chiaro o scuro, GhosttyFX risponde
  sempre con quello del sistema, anche se in Tessilla se ne sceglie un altro.

### Thread

- La UI si modifica solo sul thread JavaFX.
- GhosttyFX apre il terminale su un thread in background e lo interrompe se il pannello si chiude.
  La connessione SSH parte da lì. Le richieste compaiono nel pannello (`UserPrompts`), sul thread
  JavaFX, e si possono annullare.
- Solo il pannello in uso può dare il focus a una richiesta. Per saperlo si usa il `focusOwner`
  della scena: `isFocusWithin()` diventa falso quando è attiva un'altra finestra.
- Chiudere un pannello durante la connessione annulla l'operazione e libera ogni risorsa.

### Profili e credenziali

- `Credential` è separata da `HostProfile`: più host possono usare la stessa credenziale. Può essere
  `PasswordCredential` (utente e password) o `KeyCredential` (utente, percorso della chiave e
  passphrase). L'agent si sceglie nell'host, perché non ha segreti da salvare.
- Se un host ha una credenziale, questa sostituisce utente, metodo di accesso e chiave dell'host.
- I profili stanno in `~/.config/tessilla/profiles.json`, senza segreti: contengono solo l'ID della
  credenziale. I file creati in M3 restano leggibili.
- I segreti stanno in `~/.local/share/tessilla/vault.json`. Si rispettano `XDG_CONFIG_HOME` e
  `XDG_DATA_HOME`.
- `RouteResolver` legge le credenziali a ogni connessione, anche con **Riconnetti**. Se serve, chiede
  la password principale nel pannello. Uno sblocco vale per tutti i pannelli in attesa.
- La password salvata si prova una volta sola, poi si chiede all'utente. Nell'accesso interattivo si
  usa solo per una semplice richiesta di password, con un solo campo nascosto, mai per un codice.

### Vault

- La password principale genera con Argon2id la chiave AES-256-GCM: 256 MiB, 3 passaggi, parallelismo
  1 (circa 0,35-0,4 secondi sul computer di sviluppo). In lettura si accettano solo parametri entro
  limiti fissi (al massimo 512 MiB), controllati prima di usare la memoria.
- **Memoria:** ogni sblocco lascia circa 256 MiB da liberare. Senza un limite Java allarga l'heap e non
  restituisce la memoria, quindi Tessilla usa `-Xmx768m` (`maxHeap` in `gradle.properties`). Il limite
  riguarda solo l'heap, non la memoria nativa. Vedi anche «Memoria dei terminali».
- **Niente seconda chiave**, diversamente dal progetto iniziale: il vault è piccolo e cifrarlo di
  nuovo è immediato. Cambiare password crea salt e chiave nuovi e cifra di nuovo tutto.
- Ogni salvataggio usa un nonce nuovo. Versione, parametri e salt sono autenticati come AAD.
- Le vecchie copie del file si aprono ancora con la password che avevano. Il vault non rileva se il
  file viene sostituito con una sua vecchia copia valida **mentre è bloccato**.
- Salvataggio in un solo passaggio (`PrivateFile`), con permessi `0600`; le cartelle create hanno
  `0700`. Se un altro programma ha cambiato il file, Tessilla non lo sovrascrive. Il controllo non usa
  un blocco del file: due salvataggi nello stesso istante potrebbero sfuggirgli.
- Blocco manuale (pulsante con il lucchetto in alto a destra o `Ctrl+Shift+L`), dopo 15 minuti senza
  usare Tessilla (modificabili) e alla chiusura. Si usa l'ora del sistema, che avanza anche in
  sospensione. Le sessioni aperte restano attive. Il lucchetto è aperto finché il vault si può
  bloccare, chiuso e inattivo quando lo è già o quando non c'è un vault.
- La password principale ha almeno 10 caratteri e **non si può recuperare**.
- `Secret` nasconde il valore in `toString()`, e gli errori non riportano il testo decifrato. La chiave
  viene azzerata al blocco, ma JVM e librerie possono tenere copie dei segreti. Il vault protegge i
  **dati su disco**, non da un programma ostile che gira con lo stesso utente.
- **Sblocco con l'impronta** (opzione nelle credenziali, spenta di default), come lo sblocco rapido di
  KeePassXC. Dopo ogni avvio il vault si apre con la password principale; da lì in poi, al blocco, la
  chiave resta **solo in memoria** e un dito la riusa. Si cancella alla chiusura dell'ultima finestra,
  spegnendo l'opzione o se la password cambia in un'altra istanza.
  - Le impronte le gestisce fprintd (`/usr/bin/fprintd-list` e `fprintd-verify`): Tessilla sa solo se il
    dito è uno di quelli registrati con `fprintd-enroll`. La scelta vale per il computer
    (`quick-unlock.json` nella cartella di stato), non si sincronizza né va nei backup.
  - L'opzione compare solo se c'è un lettore con almeno un dito registrato. La richiesta di sblocco per
    un host aspetta il dito insieme alla password; nelle credenziali il lettore si usa solo premendo
    «Usa l'impronta», per lasciarlo libero agli altri programmi.
  - Dopo 3 dita non riconosciute serve la password principale. La password resta sempre disponibile.
  - Tenere la chiave in memoria non cambia la protezione dei dati su disco, ma un programma che legge
    la memoria di Tessilla può trovarla anche a vault bloccato.

### SSH

- Ordine in modalità automatica: agent, chiave, keyboard-interactive, password, secondo i metodi
  ammessi dal server. Se l'utente sceglie un metodo, si usa solo quello.
- Host sconosciuto: si mostra l'impronta SHA-256 e si chiede conferma. Chiave revocata:
  connessione sempre bloccata.
- Chiave cambiata: la connessione viene chiusa e **non c'è un pulsante per ignorare il problema**.
  Tessilla mostra le impronte e il comando per leggere quella sul server. Continua solo se si incolla
  l'impronta verificata altrove; quella mostrata non si può copiare. Vale anche per i jump host.
  - In `known_hosts` sostituisce solo le chiavi di quell'host e di quella porta, dopo aver salvato
    `known_hosts.tessilla-backup`. Non modifica le righe con `*`, `?` o `!` né i file di sistema.
  - Si riconnette accettando solo la chiave verificata. Se ne arriva un'altra, si blocca.
- Password e chiavi non vengono mai inviate prima di aver verificato l'host. Con un jump host si
  verificano entrambe le chiavi e le credenziali di un host non vengono mai provate sull'altro.
- Canale shell con PTY `xterm-256color`, ridimensionamento, keepalive e timeout. Alla disconnessione
  il pannello resta aperto e propone di riconnettersi.
  - Quando una sessione finisce, anche con `exit`, il terminale mostra "sessione chiusa" e "Premi Spazio
    per riconnetterti". Prima esce dai programmi a tutto schermo e disattiva il mouse (`FinalMessage`).
  - Solo Spazio riconnette, quando viene rilasciato: così non arriva alla nuova sessione né al campo
    della password. Vale anche dopo una connessione non riuscita o annullata, ma non per le shell locali.
- L'inoltro dell'agent resta disattivato.
- Ogni host della catena ha un proprio client MINA. Per il jump host si apre una porta su
  `127.0.0.1`, attiva fino alla fine della connessione. Altri utenti del computer potrebbero
  raggiungere il server SSH di destinazione tramite quella porta, ma dovrebbero comunque autenticarsi.
- Se un host è noto, anche una chiave di un tipo nuovo conta come cambiata. Al server si chiede una
  chiave di un tipo già noto; questo non limita le chiavi dell'utente. I certificati degli host non
  sono supportati.
- L'agent si usa con i socket Unix di Java, senza librerie native. Il file di chiave si legge solo se
  l'agent non basta. In automatico si provano anche le chiavi predefinite non cifrate.
- **Host che non rispondono:** al massimo 10 secondi per trovare l'indirizzo (DNS) e 10 per collegarsi. Se
  l'host si collega ma poi tace, ha 30 secondi per rispondere, esclusi i tempi dell'utente. Con un jump
  host i limiti valgono per ogni passaggio.
- Durante l'attesa il pannello mostra i secondi trascorsi e **Annulla**, che ha effetto subito anche se
  un'operazione del sistema, come la ricerca DNS, non si può interrompere.
- I tab in attesa della stessa connessione condivisa falliscono insieme se l'host non è raggiungibile. Se
  fallisce l'accesso, o viene annullato, ognuno può riprovare. Prima i tab aspettavano in fila: con tre
  tab gli errori arrivavano dopo 16, 31 e 46 secondi, ora tutti dopo circa 11.
- Nei test, l'host spento è una porta locale con la coda piena, che non risponde (`SilentHost`). Non sono
  provati un DNS bloccato reale, un vero host spento e un host che si spegne con una connessione condivisa
  ancora aperta: in quel caso un nuovo terminale può aspettare fino a circa 25 secondi.
- Nei testi inviati dal server per l'accesso interattivo si tolgono i caratteri di controllo.
- **Connessioni condivise** (`ConnectionPool`): si riusa una connessione solo se percorso, accesso e porte
  sono uguali. Terminali aperti insieme aspettano lo stesso accesso. Se il server rifiuta un'altra
  shell, si apre una nuova connessione. L'ultimo terminale chiuso la termina.
- **Porte inoltrate:** per default ascoltano solo su `127.0.0.1`. Dal server si accettano solo le
  connessioni per le porte remote attive (`IncomingFilter`); ogni altra richiesta viene rifiutata.
- `~/.ssh/config` si legge solo per importare gli host, non durante la connessione.

## 6. Tappe

Ogni tappa termina con un'app utilizzabile e con i test superati. Le stime, in giornate di lavoro,
sono indicative.

### M0 · Fondamenta (fatta)
Progetto, build e terminale locale in una finestra. Vedi la sezione 8.

### M1 · Terminale solido e prova di spostamento (codice e test automatici fatti)
- **Decisione:** le viste si spostano direttamente da un contenitore all'altro. Il piano B non serve.
- `TerminalPane` contiene vista e sessione, mostra uscita ed errori e permette di riavviare. Quando la
  sessione finisce, la barra sotto il terminale ha due icone: la freccia circolare la riapre (per SSH,
  riconnette), la croce chiude il pannello. Anche la croce che nasconde l'avviso delle porte non
  aperte è un'icona; ognuna dice in un suggerimento cosa fa.
- `TerminalSession` è l'interfaccia comune: la userà anche `SshTerminal` in M3.
- Chiusura locale: `SIGHUP`, poi `SIGKILL` alla shell se dopo un secondo è ancora attiva. I processi
  staccati apposta (per esempio con `nohup` o `setsid`) non vengono cercati né terminati.
- `Appearance` definisce font e tema.

**Criterio raggiunto:** dopo 20 spostamenti il PID non cambia, e i test di chiusura non lasciano
processi attivi.

**Da provare a mano:** tasti morti e AltGr con una tastiera vera, mouse, selezione, copia e incolla,
`vim` e `tmux` (non installati sul computer di sviluppo).

### M2 · Tab, split e spostamenti (codice e test automatici fatti)
- Tab: nuovo, chiudi, rinomina, riordina. Split nelle quattro direzioni, divisori trascinabili, focus
  per direzione, ingrandimento.
- Trascinamento: pannello accanto a un altro o scambiato con esso, su un altro tab, in un nuovo tab;
  tab riordinato o unito a un altro. `Esc` annulla.
- Ogni tipo di spostamento è disponibile anche da menu. Da menu, spostare un pannello o unire un tab
  a un altro lo mette sempre a destra del pannello attivo di destinazione.
- **Tasto destro nel terminale:** Copia, Incolla, Nuovo terminale, Chiudi e Dividi (quattro direzioni). Il
  menu si apre sempre, anche nei programmi che usano il mouse, che quindi non ricevono mai il tasto destro
  (`Maiusc` serve già a selezionare). Gli altri tasti e la rotella arrivano ai programmi come prima.
  - Solo per SSH, anche **Disconnetti** e **Riconnetti**. Disconnetti lascia aperti il pannello e il suo
    testo, anche se il server non risponde più, oppure annulla la connessione in corso. Riconnetti
    sostituisce anche una sessione attiva. Entrambi chiedono conferma solo se interrompono un
    trasferimento o fanno perdere testo non salvato.
- **Chiudere i menu:** un clic fuori dal menu o `Esc` lo chiude e basta. Nessuna parte di quel clic o
  di quel tasto arriva ai programmi, agli altri pannelli o ai tab.
- **Copia e incolla:** restano anche `Ctrl+C` (copia solo se c'è una selezione, altrimenti interrompe il
  programma) e `Ctrl+V` di GhosttyFX. Dopo la copia la selezione scompare. Incollare più righe non chiede
  conferma: se la shell non supporta il *bracketed paste*, possono essere eseguite subito.
  Il tasto centrale non incolla. I test usano una clipboard separata da quella del desktop.
- **Link:** un clic apre gli indirizzi `http` e `https` nel browser (`xdg-open`), anche quelli spezzati su
  più righe dal terminale e quelli OSC 8. Anche nei programmi che usano il mouse, come Claude Code: lì il
  puntatore diventa una mano sopra un link, e il programma non riceve il clic, né un trascinamento che
  parte dal link. GhosttyFX in quel caso non cerca i link, quindi Tessilla chiama il suo metodo privato
  (`TerminalLinks`); se una versione futura lo cambia, i link restano solo dove li trova GhosttyFX. Gli altri link (`file:`, `ssh:`…) non si aprono, perché un
  programma potrebbe usarli per aprire file locali o avviare programmi. Sopra un link, il tasto destro
  offre anche **Apri link** e **Copia link**.
- **Programmi che usano il mouse** (Claude Code, `vim`, `htop`…): con `Maiusc` il mouse resta
  al terminale: si seleziona testo e si aprono i link, e il programma non riceve quei clic. Una selezione
  iniziata così continua fino al rilascio del tasto del mouse, anche senza `Maiusc`. Lo fa GhosttyFX dalla
  0.1.244; un programma può però chiedere per sé anche `Maiusc` (XTSHIFTESCAPE). La selezione che il
  programma disegna da sé, senza `Maiusc`, è sua: **Copia** non la vede, ma il programma può copiarla con
  OSC 52.
- **Copia chiesta dal programma** (OSC 52), per esempio il tasto `c` del login di Claude Code: il testo va
  negli appunti, al massimo 1 MiB. Le richieste di leggere gli appunti non ricevono risposta, e una
  richiesta vuota non li svuota.
- **Stesso comando su più terminali** (menu del terminale o `Ctrl+Shift+X`): una finestrella chiede il
  comando e lo scrive in tutti i terminali **del tab che si sta guardando**, dicendo quanti sono; gli
  altri tab restano come sono e i terminali con la sessione finita vengono saltati. Le frecce `↑` e `↓`
  ripropongono i comandi già eseguiti (`~/.local/state/tessilla/command-history.json`, `TextHistory`),
  `Esc` torna a quello che si stava scrivendo. La tastiera non si sposta dal pannello in uso. Con un
  solo terminale la voce di menu è disattivata.
- **Nome del tab:** quello scelto rinominandolo; altrimenti il nome della connessione, per gli host
  salvati e per quelli rapidi, e il titolo scritto dal programma per i terminali locali, che un nome
  non ce l'hanno. Con più pannelli, il nome è seguito dal loro numero.
- **Avvisi dei programmi:** quando un programma suona la campanella o manda una notifica (OSC 9 o 777),
  sul suo tab compare una campanella, e il testo si legge passandoci sopra. Solo se il terminale non è in
  vista, o la finestra non è quella attiva; sparisce appena lo si guarda. Il testo viene dal programma:
  sta su una riga, è limitato a 300 caratteri e non contiene caratteri di controllo.
  Se non si sta usando nessuna finestra di Tessilla, la notifica (non la campanella) compare anche sul
  desktop, al massimo una ogni 10 secondi per terminale; si disattiva dalle preferenze. Solo su Linux,
  con `notify-send` (`DesktopNotices`).
- **Avanzamento dei programmi:** se un programma lo comunica (OSC 9;4), il tab mostra la percentuale, o
  `…` se non è nota, in rosso dopo un errore. Con più pannelli vale quello attivo, se ne ha uno. Dopo 15
  secondi senza notizie sparisce, come in Ghostty: un programma interrotto non lo toglie.
- Conferma prima di chiudere un pannello, un tab o la finestra con programmi in esecuzione. Il
  controllo cerca processi figli della shell, anche in background. Non rileva i programmi avviati
  con `exec`, che sostituiscono la shell.
- Chiudendo l'ultimo tab, l'ultimo pannello o tutti i tab la finestra non si chiude: resta un nuovo
  terminale locale, così non si perde la finestra chiudendo quello che contiene. La finestra si chiude
  con il suo pulsante, con `Ctrl+Shift+Q` e quando il suo ultimo tab passa a un'altra finestra.

| Scorciatoia | Azione |
|---|---|
| `Ctrl+Shift+T` / `Ctrl+Shift+W` | Nuovo tab / chiudi pannello |
| `Ctrl+Shift+E` / `Ctrl+Shift+O` | Dividi a destra / sotto |
| `Alt+frecce` / `Alt+Shift+frecce` | Cambia pannello / scambia con il vicino |
| `Ctrl+Shift+M` | Ingrandisci o ripristina |
| `Ctrl+Shift+N` | Sposta il pannello in un nuovo tab |
| `Ctrl+PagSu` / `Ctrl+PagGiù` | Tab precedente / successivo |
| `Ctrl+Shift+PagSu` / `Ctrl+Shift+PagGiù` | Sposta il tab a sinistra / a destra |
| `Ctrl+Shift+R` | Rinomina il tab |
| `Ctrl+Shift+C` / `Ctrl+Shift+V` | Copia / incolla, nel terminale o nel campo di testo in uso |
| `Ctrl+Shift+X` | Esegui un comando in tutti i terminali del tab |
| `Ctrl+Shift+D` | Apre o chiude il gestore file (locale e remoto) |
| `Ctrl+Shift+S` / `Ctrl+Shift+G` | Mostra o nasconde i file remoti / le porte inoltrate |
| `Ctrl+Shift+I` | Nuova finestra |
| `Ctrl+Shift+J` | Sposta il pannello in una nuova finestra |
| `Ctrl+Shift+Q` | Esci da Tessilla, chiudendo tutte le finestre |

Queste sono le combinazioni predefinite e non arrivano ai programmi nel terminale. Si cambiano nelle
impostazioni (`Ctrl+Shift+P`). Se una combinazione scelta dall'utente è uguale a quella predefinita di
un altro comando, vale la scelta dell'utente e l'altro comando resta senza scorciatoia.

**Criterio raggiunto nei test:** gli spostamenti conservano sessione, testo e focus, e un rilascio
annullato non cambia nulla.

**Da provare a mano:** trascinamento con un mouse vero, scorciatoie con una tastiera vera, uso con
molti tab (oltre la larghezza della finestra non c'è ancora lo scorrimento).

### M3 · SSH (codice e test automatici fatti)
- Terminali SSH con agent, chiavi, accesso interattivo (MFA) e password; `known_hosts`; un jump host;
  riconnessione.
- Host salvati con gruppi e ricerca, e connessione rapida (`utente@host:porta`). L'elenco si apre con
  il pulsante con il server, in alto a destra, o con `Ctrl+Shift+H`.
- **Menu delle connessioni** (pulsante con la spina, accanto a quello che apre un nuovo tab): i
  recenti, i preferiti e poi tutti gli host, con i gruppi come sottomenu. Scegliendone uno la
  connessione si apre in un tab nuovo di quella finestra e l'host passa tra i recenti, come
  nell'elenco; l'ultima voce apre l'elenco completo. Gli host si rileggono ogni volta che il menu si
  apre, quindi una modifica c'è subito.
- `profiles.json` non contiene password e si salva in un solo passaggio. Se non è leggibile, l'app non
  lo sovrascrive.
- Le credenziali si inseriscono al momento e **non vengono salvate**.
- Un terminale SSH aperto conta sempre come attivo, quindi prima di chiuderlo si chiede conferma.

**Criterio raggiunto nei test:** coperti i metodi di autenticazione, host sconosciuto, chiave
cambiata, jump host, annullamento e ridimensionamento.

**Da provare a mano:** i tuoi server, MFA reale, la finestra degli host e la scelta del file.

### M4 · Vault e gestione delle credenziali (codice e test automatici fatti)
- Scheda **Credenziali** delle impostazioni (`Ctrl+Shift+K`): creare, sbloccare e bloccare il
  vault, gestire le credenziali e cambiare la password principale.
- I segreti salvati non vengono mai mostrati: un campo vuoto mantiene quello esistente.
- Una credenziale usata da un host non si può eliminare: vengono mostrati gli host che la usano.
- Il blocco chiude i moduli aperti nella scheda **Credenziali** e cancella il testo digitato.

**Criterio raggiunto nei test:** ricreando tutto dai file, come dopo un riavvio, ci si connette
sbloccando il vault. I segreti di prova non compaiono in chiaro né in Base64 nei file di Tessilla, e
non compaiono nei log, compresi quelli di debug (`FINE`).

**Da provare a mano:** la scheda **Credenziali** nell'app, un server reale, il blocco dopo 15 minuti
e dopo una sospensione.

### M5 · Rifinitura e distribuzione (codice e test fatti, pacchetto da completare)
- **Impostazioni** (pulsante **⋮** in alto o `Ctrl+Shift+P`), con le schede **Preferenze**,
  **Colori**, **Credenziali**, **Backup** e **Cloud**. Le preferenze (`~/.config/tessilla/settings.json`)
  sono tema, colori, font, dimensione, blocco del vault, ripristino e scorciatoie. Valgono subito, anche
  per i terminali aperti. Un file non valido non viene sovrascritto.
- **Colori** dei terminali (scheda **Colori**): uno schema per il tema chiaro e uno per lo scuro, con
  anteprima e ricerca. Ci sono quelli di Tessilla e 191 della comunità, convertiti da quelli di Tabby. La
  scelta si salva e si applica subito.
  - Si salva una copia completa dello schema scelto. Modificare uno schema incluso ne crea una copia
    personale; solo gli schemi personali si possono cambiare o eliminare.
  - **Palette di 256 colori:** si può generare dai 16 di base, mescolandoli in CIELAB. Con gli schemi
    chiari va dallo scuro al chiaro, come si aspettano i programmi, a meno che sia **armoniosa**. Su tutti
    i 191 schemi, i colori differiscono da quelli di Tabby al massimo di 1 su 255.
  - **Per ogni host:** la scheda **Colori** del suo modulo può scegliere uno schema, usato in entrambi i
    temi al posto di quello generale. Si salva una copia completa nell'host, con il resto del modulo, e
    vale subito anche per i suoi terminali aperti. Si importa da Tabby, anche se viene dal gruppo o dai
    valori predefiniti. Gli host senza schema non hanno il campo `colors` in `profiles.json`: le versioni
    che non lo conoscono **rifiutano tutto il file** appena un host ha uno schema.
- **Cloud:** sincronizza **solo le preferenze**, con un file non cifrato su un server WebDAV. Host,
  credenziali e vault non vengono inviati.
  - Utente e password sono in una credenziale del vault: se è bloccato, la sincronizzazione aspetta.
    `sync.json`, nella cartella di configurazione, contiene solo il suo identificativo.
  - Serve HTTPS (HTTP solo su questo computer). I reindirizzamenti non vengono seguiti, quindi la password
    non arriva ad altri server. Dopo un accesso rifiutato, la sincronizzazione automatica si ferma.
  - Le preferenze qui e nel cloud si confrontano con le ultime uguali (`sync-state.json`, nella cartella di
    stato). Se è cambiato un solo lato, si aggiorna l'altro. Se sono cambiati entrambi, o non si conoscono
    le ultime uguali, **decide l'utente**.
  - Prima di scrivere si rilegge il file e, se il server lo permette, si usa `If-Match`. Dopo si controlla
    che sia stato salvato. Senza `ETag` resta un intervallo brevissimo in cui due computer possono scrivere.
  - Prima di usare le preferenze del cloud si salvano quelle attuali in `settings-before-sync.json`. Non si
    ricevono mentre le schede Preferenze e Colori hanno modifiche non salvate.
- **Backup:** esporta in un solo file `.tessilla-backup` le parti scelte tra preferenze, host e vault.
  - Le parti hanno lo stesso formato dei loro file. Il vault resta cifrato, quindi esportarlo non
    richiede la password e per importarlo serve quella che aveva al momento dell'esportazione.
    Preferenze e host non sono cifrati. Le chiavi SSH, il layout e `known_hosts` non sono compresi.
  - Per esportare si parte dalla cartella Documenti: `XDG_DOCUMENTS_DIR` nell'ambiente, oppure in
    `user-dirs.dirs`. Se non esiste, si parte dalla home.
  - Il file ha permessi `0600`. L'esportazione sostituisce solo altri backup leggibili.
  - L'importazione non elimina host né credenziali. Quelli con lo stesso ID restano come sono, oppure
    vengono sostituiti se l'utente lo chiede. Le preferenze importate sostituiscono quelle attuali.
  - Se c'è già un vault, deve essere sbloccato e mantiene la sua password. Altrimenti se ne crea uno
    con la password del backup, con salt e parametri nuovi.
  - Prima si controlla tutto, poi si importano credenziali, host e preferenze, in quest'ordine. Con una
    password errata non cambia nulla. Se un salvataggio successivo non riesce, Tessilla mostra che cosa
    ha già importato; si può riprovare.
  - Le finestre aperte usano subito i dati importati, per non salvare di nuovo quelli vecchi.
- **Scorciatoie:** si rifiutano i doppioni e le combinazioni che servono al terminale o alla shell. Un
  test le confronta con quelle di GhosttyFX. I conflitti con il desktop non si possono rilevare.
- **Layout** (`~/.local/state/tessilla/layout.json`): contiene disposizione, nomi dei tab e tipo di
  sessione, con l'ID dell'host salvato o l'indirizzo della connessione rapida. Non contiene testo dei
  terminali né segreti. Le shell locali ripartono da capo; SSH chiede conferma. Massimo 10 finestre, con
  50 pannelli ciascuna (da M7).
  Solo la prima istanza di Tessilla usa il file. Disattivando il ripristino, il file viene eliminato.
- **Versione:** è in basso nelle preferenze. Gradle la prende da `build.gradle`, senza `-SNAPSHOT`, e
  la scrive nelle risorse (`version.properties`).
- **Pacchetto:** `./gradlew packageDeb` crea `build/distributions/tessilla_0.27.0_amd64.deb`, con runtime
  Java e JavaFX nel module path. `-PruntimeJdk=/percorso` sceglie il JDK 27 da includere.
- **Icona:** `packaging/icons/tessilla-source.png` (1312 pixel, sfondo trasparente) è usata da finestre,
  barra delle applicazioni e pacchetti. `render.sh` ne ricava con ImageMagick i PNG da 16 a 512 pixel,
  da cui nascono anche le icone per Windows e macOS. Con X11 JavaFX passa al desktop solo quella da 128
  pixel, che il desktop adatta.
  Le icone precedenti, con le tessere, sono in `packaging/icons/previous/`: per ripristinarle si copia
  `previous/tessilla-source.png` su `tessilla-source.png` e si lancia `render.sh`.
- **Licenze:** quelle delle librerie stanno in `licenses/` dentro il pacchetto. I testi che mancano nei
  JAR sono copie originali in `packaging/licenses`, con le fonti in `SOURCES.txt`. Se una libreria non
  ha una licenza, il pacchetto non viene creato. Le librerie native contengono anche simdutf, Highway,
  Wuffs e libffi; uucode è tra le dipendenze di Ghostty.

**Prima di distribuire il pacchetto:**
- Controllare gli schemi colore: la raccolta ha licenza MIT, ma gli eventuali diritti sui singoli schemi
  sono dei loro autori. Le licenze sono in `packaging/licenses/color-schemes`.
- Crearlo con un OpenJDK 27: quello di prova contiene il **JDK di Oracle**, la cui licenza va verificata.
- Far controllare gli obblighi delle licenze, compreso il codice sorgente da rendere disponibile per
  pty4j (EPL 1.0) e JavaFX (GPLv2 con Classpath Exception). I testi da soli potrebbero non bastare.
- Alcune licenze vengono dalla revisione più recente del progetto e non da quella inclusa (GhosttyFX,
  pty4j, simdutf, Wuffs, uucode, libffi); JavaFX viene dal ramo `jfx27`. Vanno confrontate.
- Provare installazione, aggiornamento e rimozione in una macchina virtuale. Alcune dipendenze hanno
  nomi recenti (per esempio `libasound2t64`): il pacchetto è per Linux Mint 22 e Ubuntu 24.04, altri
  sistemi sono da verificare.

### M6 · File remoti con SFTP (codice e test automatici fatti)
- **Pannello** accanto al terminale SSH: navigazione, filtro, creazione, rinomina, eliminazione e
  passaggio alla cartella del terminale, se la shell la comunica. Si apre dal menu del pannello o con
  `Ctrl+Shift+S` e usa la connessione del terminale (`sshd-sftp`), senza un altro accesso.
- **Trasferimenti** di file e cartelle, anche trascinando i file dal desktop (più file insieme da M9), con
  avanzamento, velocità e annullamento. Per i file già presenti si sceglie se sostituire o saltare.
- **File completi:** si scrive in un file temporaneo, rinominato solo alla fine. Un file remoto si
  sostituisce solo con la rinomina atomica (`posix-rename`); se manca, non viene modificato. Si
  mantengono i permessi, ma il proprietario può cambiare.
- **Annullamento:** ogni trasferimento ha il proprio canale, chiuso per annullare anche se il server
  non risponde. Un altro canale elimina il file temporaneo; se la connessione è caduta, può restare.
- **Sicurezza:** i nomi del server non possono uscire dalla cartella scelta. I link dentro le cartelle
  non si seguono. Nei download non si scrive attraverso i link locali. Limiti: 100 livelli e 100.000
  elementi per trasferimento.

**Limiti:** non si può trascinare un file dal pannello al desktop. La ripresa dei trasferimenti e la
modifica dei permessi sono state aggiunte in M9. Terminando la shell (`exit`) si interrompono i trasferimenti. I nomi remoti che
non sono in UTF-8 potrebbero non funzionare.

**Da provare a mano:** un server reale, il trascinamento con un mouse vero, le finestre di scelta e
conferma, la cartella del terminale e file grandi su una rete lenta o interrotta.

### M7 · Connessioni, porte, importazione e finestre (codice e test automatici fatti)
- **Riuso delle connessioni:** uno split o un altro terminale sullo stesso host non chiede un nuovo
  accesso. Si può disattivare per ogni host. Se cade la connessione, cadono tutti i suoi terminali.
- **Port forwarding** locale, remoto e dinamico (SOCKS). Le porte si salvano nell'host, dove si aprono
  alla connessione, oppure si gestiscono dal pannello **Porte inoltrate** (`Ctrl+Shift+G`). Se una porta
  non si apre, un avviso lo segnala e il terminale funziona lo stesso.
- **Gruppi** degli host: si aprono e si chiudono con un clic, oppure con `←`, `→`, Spazio o Invio. Quelli
  chiusi restano tali anche dopo un riavvio (`~/.local/state/tessilla/host-groups.json`). I loro host
  non sono selezionati, quindi non si possono eliminare per sbaglio. La ricerca mostra tutti i risultati.
- **Recenti e preferiti** in cima alla lista degli host: gli ultimi 5 aperti con *Connetti*, doppio clic o
  *File*, poi i preferiti, scelti con la stella di ogni riga. Gli host restano anche nel loro gruppo e
  vengono contati e aperti una volta sola, nell'ordine dei gruppi. Durante una ricerca le due sezioni
  non compaiono. Dopo una connessione i recenti si aggiornano solo quando la lista viene ricaricata
  (finestra riaperta, ricerca, stella, modifica), così le righe non si spostano sotto il mouse. Sono salvati a parte, per non rendere `profiles.json` illeggibile alle
  versioni precedenti: `~/.local/state/tessilla/recent-hosts.json` e
  `~/.config/tessilla/favorite-hosts.json`. Un file dei preferiti danneggiato viene conservato con il
  suffisso `.damaged`. Non sono inclusi nel backup né nella sincronizzazione.
- **Selezione multipla** degli host, con le caselle, **Seleziona tutti**, `Ctrl`, `Maiusc` o `Ctrl+A`:
  **Connetti** (o Invio) apre un tab per ognuno e mostra il primo. Con più di 5 host chiede conferma.
  **Modifica**, **Duplica** e **File** valgono per un solo host.
- **Elimina** vale per tutti gli host selezionati, dopo una conferma, e non tocca le credenziali.
  **Seleziona tutti** riguarda solo gli host mostrati dalla ricerca. Un jump host si può eliminare solo
  insieme agli host che lo usano; altrimenti non viene eliminato nessun host.
- **Duplica**, nella finestra degli host, apre il modulo con tutte le impostazioni dell'host scelto e un
  nome nuovo. La copia ha un proprio ID e si crea solo con **Salva**.
- **Importazione** dalla finestra degli host (**Importa…**): si vede l'elenco e si scelgono gli host. I
  file di origine non vengono modificati.
  - **`~/.ssh/config`:** alias, modelli, `Include` e `Match all`, con le precedenze di OpenSSH. Non si
    esegue **mai** un comando. Si escludono gli host con `ProxyCommand`, con più di un jump host o con
    jump host in ciclo.
  - **Tabby:** profili SSH, gruppi, valori predefiniti, porte e jump host, anche da una configurazione
    cifrata. Le password del vault di Tabby si importano solo se richiesto, nel vault di Tessilla. Non si
    importano le passphrase delle chiavi né gli host che usano un proxy.
- **Più finestre:** pannelli e tab passano a un'altra finestra, nuova o già aperta, **senza interrompere
  la sessione**. Si usano il menu del pannello o del tab e, per una nuova finestra, `Ctrl+Shift+J`.
  - Vault, impostazioni, connessioni e layout sono comuni. Gli host si aprono nella finestra principale
    usata per ultima.
  - Il vault si blocca quando si chiude l'ultima finestra.
  - Chiudendo una finestra alla volta, al riavvio si riapre **solo l'ultima**. Per ritrovarle tutte si
    esce con `Ctrl+Shift+Q`.

**Limiti:** non si può trascinare un pannello da una finestra all'altra. Le finestre non ricordano
posizione e dimensioni. Chiudere la finestra da cui sono stati aperti host, credenziali o impostazioni
chiude anche quella finestra secondaria, e le modifiche non salvate si perdono.

**Da provare a mano:** un server reale con più terminali e porte, l'importazione dei tuoi file e lo
spostamento fra finestre su più schermi.

### M8 · Gestore file, SCP e comando iniziale (codice e test automatici fatti)
- **Gestore file** (`Ctrl+Shift+D`, menu del pannello o pulsante **File** negli host): file locali a
  sinistra e remoti a destra, al posto del terminale, che resta attivo. **Mostra il terminale** torna
  alla vista affiancata con i soli file remoti.
  - Si copia con i pulsanti, con `F5` o trascinando. `Tab` cambia lista, `Ctrl+R` aggiorna, `F2`
    rinomina e `Canc` elimina. Un doppio clic su un file non lo copia.
  - **Indietro** e **Avanti** nella barra delle cartelle, `Alt+Backspace` e `Alt+Shift+Backspace`, o i
    tasti laterali del mouse, ripercorrono le cartelle aperte, separatamente per ogni lista. Una
    cartella che non si apre non entra nella cronologia, che tiene le ultime 100. `Alt+frecce` resta
    per spostarsi fra i pannelli.
  - Ci sono anche permessi e proprietario. Cliccando sui titoli si cambia l'ordine, con le cartelle
    sempre per prime. Dal pannello locale si può trascinare anche verso altri programmi.
  - **Navigazione sincronizzata** (pulsante con la catena, solo con i due pannelli), come in WinSCP:
    cambiando cartella in una lista, l'altra fa lo stesso spostamento relativo (entrare in sottocartelle,
    salire, passare a una cartella vicina). Se l'altra lista non può seguire, per esempio perché la
    cartella non esiste, la navigazione sincronizzata si disattiva e un messaggio spiega perché. Si
    disattiva anche tornando al terminale, perché la lista locale non sarebbe visibile.
- **Comando iniziale** (per host): viene scritto in ogni nuovo terminale, anche dopo uno split o una
  riconnessione. È separato dalla shell per i file, perché non tutti i comandi avviano una shell.
- **Password per sudo** (per host, attiva di default): come in Tabby, quando l'ultima riga del terminale
  è la richiesta di `sudo` per l'utente dell'accesso, o quella di `sudo-rs`, compare un suggerimento e
  **Invio** scrive la password salvata. Qualsiasi altro tasto, o nuovo output su un'altra riga, toglie il
  suggerimento. Funziona solo con una credenziale con password. Se sudo chiede di nuovo subito dopo, la
  password è sbagliata e quel terminale non la propone più. Se l'opzione è attiva, non viene scritta nel
  file degli host, così le versioni precedenti continuano a leggerlo.
- **SCP:** il protocollo si sceglie per ogni host. **Shell per i file** indica il comando che avvia la
  shell, per esempio `sudo su -`.
  - Comandi e trasferimenti (`scp -f` e `scp -t`) usano **la stessa shell**, quindi lo stesso utente. Il
    canale non ha un terminale e ogni risposta finisce con un codice casuale.
  - L'elenco viene da `find -printf`, non da `ls`. I nomi vengono protetti e non diventano mai comandi.
  - Un file nuovo non ne sovrascrive altri. Una sostituzione avviene in un solo passaggio e mantiene
    permessi e, se possibile, proprietario e gruppo.
  - Se un trasferimento si ferma a metà, la shell viene chiusa perché il suo stato non è certo.

**Limiti:** con SCP sul server servono `scp`, `find` di GNU e coreutils; altrimenti si usa SFTP. `sudo`
deve funzionare **senza password** (`NOPASSWD`) e senza terminale. Con `sudo su -` si lavora come root: i
file **nuovi** appartengono a root, e non ci sono altre conferme oltre a quelle normali. Attributi come
ACL e contesti SELinux impostati a mano possono andare persi nelle sostituzioni. L'eliminazione locale
non usa il cestino. Le connessioni rapide usano SFTP e non hanno un comando iniziale.

**Da provare a mano:** un server reale con `sudo su -`, il trascinamento con un mouse vero e file grandi.

### M9 · Funzioni avanzate dei file (codice e test automatici fatti)
- **File insieme:** il numero si sceglie nelle impostazioni (**File da copiare insieme**, da 1 a 8, 6 per
  default) e vale per ogni gestore file aperto. Cambia subito: se aumenta, partono altri canali; se
  diminuisce, i file già iniziati continuano. Il massimo è 8 perché di solito un server ammette 10 canali
  per connessione, e un terminale e l'elenco dei file ne usano due. Se il server rifiuta il primo canale
  mentre altri trasferimenti ne usano, si riprova finché se ne libera uno.
- **Avanzamento:** sotto la barra totale c'è una barra per ogni file in corso, che mantiene la sua riga
  finché non finisce. Per un solo file basta la barra totale. Il riquadro cresce con il contenuto, fino a
  320 pixel o a metà del pannello.
- **Tempo:** durante la copia si vede il tempo trascorso e alla fine quello totale, anche se il trasferimento
  è in pausa, annullato o non riuscito. Comprende la preparazione e tutti i tentativi, ma non le pause né
  l'attesa di altri trasferimenti.
- **File già presenti:** prima di un caricamento si controllano insieme, con un solo viaggio di rete per
  gruppo (64 file con SFTP, 200 con SCP), così un server lontano non fa aspettare secondi. Non si usa
  l'elenco della cartella, che può essere lungo e non vede tutti i nomi. Appena si rilasciano i file compare
  una riga, che si può annullare. Finché non c'è una risposta, gli stessi file rilasciati di nuovo nella
  stessa cartella sono ignorati.
- **Trasferimenti:** i canali (6, se non si cambia l'impostazione) sono divisi tra più file e trasferimenti. Bastano due file per copiarli
  insieme. I file si prendono a turno dagli elementi scelti, così le cartelle avanzano insieme, e si
  vedono tutti quelli in corso. Un trasferimento cede i canali in più agli altri e li riprende quando si
  liberano. Se il server ne rifiuta alcuni, si continua con gli altri. OpenSSH di solito ne permette 10
  per connessione, compresi i terminali. Per questo i file incompleti si eliminano con i canali già
  aperti o, se non si può, con uno nuovo alla volta. Le copie mantengono la data di modifica, se il server lo permette.
- **Pausa e ripresa** (file da almeno 1 MB): anche dopo un errore, una riconnessione o un riavvio,
  ripetendo la stessa copia. `~/.local/state/tessilla/transfers.json` collega ogni file parziale a host,
  origine, dimensione, data e destinazione. Se l'origine cambia si ricomincia. Prima di riprendere si
  confrontano gli ultimi 256 KB già copiati. Un file parziale è usato da un solo trasferimento alla
  volta. **Annulla** e **✕** lo eliminano; se il server non è raggiungibile, può restare.
- **Permessi e proprietario** (`F9` o tasto destro): anche per il contenuto delle cartelle, dopo una
  conferma e senza seguire i link. Con SFTP, proprietario e gruppo si indicano con UID e GID.
- **Pulsanti dei due elenchi:** icone di Font Awesome con una descrizione, che compare anche se il pulsante
  è disabilitato.
- **Registro** (pulsante **Registro**): operazioni sui file, locali e remote, con ora, elemento, durata,
  esito ed eventuale errore; nei trasferimenti c'è una riga per file. Si può copiare, svuotare o limitare
  agli errori. Resta in memoria, separato per ogni terminale, fino a 5.000 operazioni, anche se si
  chiudono i file o ci si riconnette. Non contiene password né il contenuto dei file.
- **Errori e nuove cartelle:** gli errori sono in un avviso sopra gli elenchi. Una nuova cartella viene
  selezionata; se il filtro la nasconderebbe, il filtro si svuota.
- **Preferiti** (★): ci sono quelli di questo computer, quelli di ogni host e quelli **condivisi** da tutti
  gli host. Per ogni host si ricorda anche l'ultima cartella locale. Stanno in
  `~/.config/tessilla/places.json`.
  - **Gestisci preferiti…** aggiunge, modifica, elimina, riordina (anche più cartelle insieme, o tutte dalla
    A alla Z) e sposta le cartelle tra host e condivisi. Si salva tutto insieme, o niente. Se nel frattempo
    i preferiti sono cambiati, non vengono sovrascritti e le modifiche restano nella finestra.
  - Una nuova cartella va in fondo, perché l'ordine è scelto dall'utente. Senza preferiti condivisi il campo
    `shared` non c'è: le versioni che non lo conoscono **rifiutano tutto il file**.
- **Suggerimenti nei percorsi:** mentre si scrive in uno dei due campi compaiono le cartelle che iniziano
  così. `Tab` completa e prosegue, frecce e `Invio` (o un clic) aprono quella scelta, `Esc` chiude l'elenco,
  `↓` lo riapre. Le cartelle nascoste compaiono solo dopo il punto.
- **Cartelle comuni** accanto ai file locali: Home, Scrivania, Documenti, Scaricati, Immagini, Musica e Video,
  dove le ha messe il desktop (`user-dirs.dirs`). Quelle che non esistono non compaiono; se il pannello è
  stretto restano le icone.
- **Editor** (`F4`): file UTF-8 fino a 2 MB, senza copie temporanee sul computer. Si rifiutano i file che
  non si potrebbero salvare esattamente. Prima di salvare si confronta **tutto il contenuto**. Se è
  cambiato, si chiede che cosa fare. Il salvataggio avviene in un solo passaggio. Si può sempre salvare
  una copia sul computer, anche senza connessione.
- **Confronto e sincronizzazione** (**Confronta le cartelle…**): in una direzione, sempre con anteprima e conferma.
  - Per default non elimina nulla. I file più recenti nella destinazione si scelgono uno per uno.
  - Le eliminazioni avvengono solo dopo tutte le copie. Le cartelle si eliminano solo se vuote.
  - Prima di ogni azione si ricontrolla il file: se è cambiato dopo l'anteprima, si salta. Link, file
    speciali e ciò che ha lo stesso nome sull'altro lato non si toccano.
  - Se una cartella non si può leggere, il confronto fallisce: non viene mai considerata vuota.
- **Azioni sui file del server** (tasto destro, che mostra anche i tasti; valgono solo nell'elenco):
  - **Duplica** (`Shift+F5`) e **Sposta in** (`Shift+F6`): le destinazioni si controllano tutte prima di
    cominciare e non si sostituisce mai nulla. La copia avviene sul server. Con SFTP di solito non si può
    spostare un file su un altro disco. `F8` elimina, come `Canc`.
  - **Copia negli appunti** (`Ctrl+C`) scarica i file in una cartella privata in `~/.cache/tessilla/clipboard`
    e poi li mette negli appunti, anche nel formato di Nemo e Nautilus. La cartella si elimina alla chiusura
    di Tessilla; se il programma si interrompe, la volta dopo che serve. **Incolla qui** (`Ctrl+V`) carica i
    file degli appunti, anche tra host diversi.
  - **Comandi:** touch, tar/gzip (creazione ed estrazione), grep, stampa, confronto e checksum SHA-256 tra
    un file del server e uno locale, rinomina multipla con anteprima, URL HTTP.
  - **Nomi:** nel terminale (`Ctrl+Invio`, percorsi completi e protetti, senza Invio), negli appunti
    (`Ctrl+Shift+C`, con i percorsi `Ctrl+Alt+C`) e come URL `sftp://` o `scp://`, senza password. I nomi con
    caratteri di controllo sono rifiutati, perché in un terminale potrebbero eseguire comandi.
  - Duplica, touch, tar, grep e checksum richiedono **una shell sul server**, anche con SFTP, e alcuni
    comandi GNU. Con SCP usano quella dell'host, per esempio `sudo su -`. Con SFTP prima si controlla che
    lo stesso percorso indichi lo stesso file anche per la shell: se non è così, non si esegue nulla.
  - I nomi dei file sono sempre argomenti e mai parte dei comandi. Ogni comando ha il suo canale e si può
    annullare. Anche chiudendo i file o perdendo la connessione, sul server si fermano tutti i processi e si
    elimina ciò che è incompleto: il risultato di una copia o di un archivio compare solo quando è completo.
    Un'estrazione interrotta lascia invece ciò che ha già estratto.
  - Estraendo, i file che esistono già restano come sono. Estrarre come root un archivio di cui non ci si
    fida resta pericoloso, perché può contenere permessi e proprietari qualsiasi.
  - Stampa (`lp`, fino a 50 MB) e confronto (`diff`, fino a 10 MB) usano i programmi del computer e non
    lasciano copie temporanee. La ricerca mostra al massimo 1 MB di risultati.
  - L'ultimo sito usato per gli URL HTTP è in `places.json`, nel campo `site` dell'host. Se nessuno lo usa,
    il campo non c'è: le versioni che non lo conoscono **rifiutano tutto il file**.
- `F7` crea una cartella e `Shift+F4` un file vuoto, nell'elenco in uso. Ci sono anche i pulsanti e, per il
  server, il menu del tasto destro. Non si sostituisce mai nulla che esiste già, e il nuovo elemento viene
  selezionato.

**Sicurezza (corretto):** con SCP, se `scp` si chiudeva di colpo durante un caricamento, la shell poteva
**eseguire come comandi** i dati rimasti, anche come root. Riguarda le versioni con SCP fino alla 0.3.0
creata prima di questa correzione. Ora, se il programma che riceve i dati fallisce, la shell si chiude.

**Limiti:** tra l'ultimo controllo e l'azione resta un istante in cui un altro programma può cambiare un
file. Il controllo prima della ripresa non confronta tutto il file. L'editor apre un file alla volta e
non ha ricerca né colori; con SFTP il salvataggio può cambiare il proprietario. La sincronizzazione non
è continua né nei due sensi contemporaneamente e non ha filtri. Non si possono aprire i file con un
programma esterno.

**Totale indicativo dopo M0:** 24-31 giornate.

### M10 · Italiano e inglese
- **Testi:** sono in `messages_it.properties` e `messages_en.properties` (`app/tessilla/i18n`), con le stesse
  chiavi, e si leggono con `Texts.tr("chiave", valori…)`. Non si usa `MessageFormat`: gli apostrofi sono
  caratteri normali. Ogni frase è un testo intero, perché l'ordine delle parole cambia.
- **Scelta:** nelle impostazioni, **Sistema**, **Italiano** o **English**. Vale **dal prossimo avvio**, quindi un
  testo non si tiene mai in un campo statico. Sistema usa l'inglese se la lingua non è l'italiano. La
  lingua vale anche per i testi di JavaFX e per i decimali.
- **Aggiornamento:** un `settings.json` senza lingua resta in italiano, perché prima c'era solo quello. Senza
  file, si segue il sistema. Il campo `language` fa rifiutare il file alle versioni precedenti: con la
  sincronizzazione, prima si aggiornano tutti i computer.
- Non si traducono i dati salvati, come i nomi degli schemi di colori, né i messaggi dei programmi
  e dei server.
- **Test:** le due lingue devono avere le stesse chiavi e gli stessi valori, ogni testo usato deve esistere e ogni
  testo deve essere usato. Gli altri test controllano i testi italiani, con qualunque lingua del sistema.
- **Nuova lingua:** un nuovo file, più una voce in `Language` e la scelta del file in `Texts`.

### M11 · Server MCP per Claude
- **Scopo:** Claude (o un altro client MCP) usa Tessilla per aprire connessioni agli host salvati, eseguire
  comandi, usare shell interattive, leggere, scrivere, modificare e trasferire file.
- **Tab e terminali dell'utente** (`TerminalTools`, con `AssistantTerminals` dal lato dell'interfaccia):
  l'assistente fa quello che fa l'utente con le schede. `list_terminals` dà gli id di finestre, tab e
  pannelli; `open_terminal` e `split_terminal` aprono una sessione in un tab nuovo o accanto a un'altra;
  `open_files` apre un tab con il file manager su un host, come il pulsante dei file nella lista host;
  `focus_terminal`, `move_terminal`, `rename_tab`, `close_terminal` e `close_tab` spostano e chiudono;
  `read_terminal` restituisce le ultime righe di quello che il terminale mostra, scrollback compreso, e
  `write_terminal` ci scrive dentro come farebbe la tastiera. Le chiamate arrivano dai thread del server
  e vengono passate al thread di JavaFX, con un'attesa lunga perché chiudere può chiedere conferma
  all'utente. Per leggere il testo serve un metodo interno di GhosttyFX, come per i link: se cambia, la
  lettura torna vuota e il resto continua a funzionare.
- **Dove:** il server gira **dentro Tessilla** (`app.tessilla.mcp`), non in un processo a parte. Così usa gli
  stessi host, lo stesso vault e lo stesso `ConnectionPool` dei terminali: una connessione già aperta da un
  terminale viene riusata senza un nuovo login. `SshSession` (in `ssh`) è una connessione senza terminale.
- **Trasporto:** "Streamable HTTP" del protocollo MCP, solo con risposte JSON (nessuno stream SSE), su
  `127.0.0.1` alla porta 47821, percorso `/mcp`. Serve il modulo `jdk.httpserver`, aggiunto ai moduli del
  pacchetto. Implementato a mano con Jackson: l'SDK Java di MCP usa Jackson 2.
- **Sicurezza:** spento per default. Ogni richiesta deve avere `Authorization: Bearer <token>`; il token
  (32 byte casuali) sta in `~/.config/tessilla/mcp.json`, leggibile solo dal proprietario, ed è escluso da
  backup e sincronizzazione. Le richieste con un `Origin` o un `Host` che non è locale vengono rifiutate,
  perché una pagina web non possa usare il server attraverso il browser. Chiave dell'host, password,
  password principale e, se attiva, la **conferma di ogni connessione** vengono chieste in una finestra di
  Tessilla (`WindowPrompts`), mai all'assistente.
- **Strumenti:** `list_hosts`, `connect`, `disconnect`, `run_command` (canale exec, con timeout e output
  limitato a 256 KiB), `shell_open`/`shell_send`/`shell_read`/`shell_close` (shell con PTY; l'output viene
  ripulito dalle sequenze del terminale), `list_files`, `file_info`, `read_file` (testo per righe o base64),
  `write_file` (file temporaneo e poi spostamento, quindi il file appare completo o non appare), `edit_file`
  (sostituzione esatta con `RemoteText`, che rifiuta il salvataggio se il file è cambiato nel frattempo),
  `make_folder`, `move_file`, `delete_file`, `upload`, `download` (anche cartelle) e `open_terminal`, che apre
  un tab visibile all'utente. La connessione `local` è questo computer, per `run_command` e le shell.
- **Impostazioni:** scheda **Claude** nella finestra delle impostazioni: attivazione, porta, conferma delle
  connessioni, nuovo token e il comando da copiare per Claude Code.
- **Attività:** `McpActivity` registra ogni chiamata a uno strumento (argomenti, durata, esito), i client
  che si collegano e le richieste rifiutate. In memoria usa `OperationLog`, mostrato in tempo reale da
  `ActivityWindow` con lo stesso `OperationLogPane` dei file (pulsante **Mostra attività**); su disco scrive
  `~/.local/state/tessilla/mcp-activity.log` (permessi 600, ruotato a 5 MiB in `.1`), una riga all'inizio e
  una alla fine di ogni chiamata. Il contenuto dei file (`content`, `old_text`, `new_text`, `stdin`) è
  sostituito dalla sua lunghezza.
- **Claude in Tessilla:** il comando **Chatta con Claude** (pulsante ✦, `Ctrl+Shift+B`) apre un pannello
  (`ClaudePane`) a destra delle schede di quella finestra (`WorkspaceView.setSidePanel`); lo stesso
  comando ci porta la tastiera o, se è già lì, lo nasconde senza perdere la conversazione. Il pannello
  guida il vero Claude Code (`ClaudeChat`) senza terminale, come fa l'Agent SDK: `-p` con
  `--input-format`/`--output-format stream-json`, `--include-partial-messages` per il testo mentre arriva
  e `--permission-prompt-tool stdio`, per cui Claude chiede il permesso con una `control_request`
  `can_use_tool` e il pannello risponde con **Consenti**, **Consenti sempre** (i `permission_suggestions`
  diventano `updatedPermissions`) o **Rifiuta**. **Interrompi** manda la richiesta `interrupt`. Le risposte
  sono in Markdown (`MarkdownView`: titoli, elenchi, tabelle, codice selezionabile); gli strumenti usati
  sono righe che si aprono per vedere il risultato; i messaggi degli agenti avviati da Claude non vengono
  mostrati. Se Claude si ferma, il messaggio successivo lo riavvia con `--resume` nella stessa
  conversazione. Il messaggio può dire quale scheda l'utente sta guardando. I messaggi inviati (`ChatHistory`,
  `~/.local/state/tessilla/claude-history.json`, permessi 600, gli ultimi 200, comuni a tutte le finestre)
  tornano con ↑ e ↓ quando il cursore è sulla prima o sull'ultima riga, come in una shell; Esc riporta
  il testo che si stava scrivendo. `ClaudeCode` cerca il programma
  nel `PATH` e nelle cartelle dei suoi installer e gli passa `--mcp-config` con un file privato
  (`~/.local/state/tessilla/claude-mcp.json`), perché il token non compaia fra gli argomenti visibili con
  `ps`, e `--append-system-prompt`, che gli dice di usare gli strumenti di Tessilla invece di `ssh`. Dal
  pannello si apre anche Claude Code in una scheda locale, che torna dopo un riavvio (chiave `claude`).
  Se il server è spento, Tessilla propone di attivarlo.
- **Test:** `McpHttpServerTest` (token, origine, notifiche), `McpActivityTest`, `ClaudeCodeTest`, `ClaudeChatTest`, `ChatHistoryTest` e `ClaudePaneTest` (con un finto `claude` in
  `sh`), `MarkdownViewTest`, `ActivityWindowTest` e
  `TessillaToolsTest`, con un server MINA che esegue i comandi con `/bin/sh` e serve i file con SFTP.

### Dopo la prima versione
Secret Service, trascinamento fra finestre, Windows e macOS.

## 7. Rischi

| Rischio | Come lo affrontiamo |
|---|---|
| JavaFX non disegna le emoji su questo sistema | Da valutare dopo M2: font monocromatico incluso nell'app o supporto futuro in JavaFX |
| La cronologia di GhosttyFX è fissa (10 MB) | Da proporre al progetto GhosttyFX; non modifichiamo le sue parti interne |
| GhosttyFX è giovane e usa codice nativo (un errore può chiudere l'app) | Versione fissata, prove di carico, uso confinato, JediTermFX come piano B |
| Le API in preview cambiano in JDK 28 | Pochi punti di utilizzo e JDK fissato |
| Formati delle chiavi non gestiti | Ed25519, ECDSA e RSA cifrate in formato OpenSSH provate; sshj come piano B |
| Wayland | Finora provato solo su X11 |

## 8. Verifiche già fatte

- `./gradlew build` riesce con JDK 27, Gradle 9.9.3 e le preview attive.
- **Build su GitHub** (`.github/workflows/build.yml`): a ogni push e pull request, su Ubuntu con JDK 27
  e Xvfb, con report e immagini dei test conservati come artifact. Lì i test dell'interfaccia girano su
  una macchina più lenta e carica: un test che fallisce viene **riprovato una volta**
  (plugin `org.gradle.test-retry`, attivo solo quando c'è la variabile `CI`) e il report dice quali
  sono stati riprovati. In locale non si riprova niente, così un test poco affidabile si vede subito.
- Il test esegue un comando su un PTY reale e ne controlla dimensioni e output UTF-8.
- `./gradlew run` apre l'app e mostra il prompt della shell, senza avvisi sulla configurazione di
  JavaFX.
- Chiudendo la finestra terminano sia l'app sia la shell, con codice di uscita 0.
- **pty4j:** imposta le dimensioni subito *dopo* l'avvio del processo. Un comando molto rapido può
  leggere `0 0`; quando `open()` ritorna, la dimensione è corretta.

### Risultati di M1

11 test automatici, eseguiti cinque volte di seguito senza errori. Quelli della UI richiedono un
display e aprono brevemente alcune finestre. Le immagini finiscono in `build/snapshots`.

- **Spostamenti:** 20, fra due split e due tab, con `top` attivo. Ogni volta: stesso PID, una sola
  sessione, dimensioni del PTY uguali a quelle della vista, nuovo output, vista non vuota e focus
  mantenuto. Alcune immagini sono state controllate a occhio. Fra lo spostamento e il nuovo disegno
  del programma può vedersi per un attimo il contenuto con la vecchia larghezza.
- **Chiusura:** terminano una bash interattiva con i suoi processi, un programma che ignora `SIGHUP`
  e `SIGTERM`, e una sessione chiusa mentre si sta aprendo.
- **Tastiera:** lettere accentate, `@ # € { ~`, testo composto, `Ctrl+C` e freccia in su arrivano
  corretti. Sono eventi JavaFX simulati e non sostituiscono la prova con una tastiera vera.
- **Output:** 200.000 righe ricevute fino alla fine in circa 0,1 secondi (una misura). Corretti
  anche grassetto, corsivo, truecolor, caratteri giapponesi e bordi.

**Limiti trovati:**
- **Emoji:** occupano lo spazio giusto ma non si vedono. Su questo sistema non le disegna neanche un
  semplice testo JavaFX, e JavaFX non elenca il font Noto Color Emoji, che pure è installato.
- **Cronologia:** GhosttyFX la limita a 10 MB e `TerminalView` non permette di cambiarla. Nella
  prova con righe molto corte ne sono rimaste circa 8.700; il numero varia con il contenuto.

### Risultati di M2

49 test in tutto, compresi quelli di M1, eseguiti cinque volte di seguito senza errori.

- **Modello:** 30 test. Dieci sequenze casuali, 20.000 operazioni in tutto: dopo ognuna non mancano
  pannelli, non ce ne sono di doppi e lo spazio è tutto occupato.
- **Interfaccia:** 8 test con shell vere, con eventi simulati inviati solo alla finestra di prova.
  Sette spostamenti di fila con quattro shell: stessi PID, nessuna sessione riaperta, focus giusto,
  dimensioni del PTY del pannello attivo uguali alla vista. Alla fine il testo è ancora presente.
- **Annullamento:** `Esc` durante l'anteprima, rilascio fuori dalla finestra o sul pannello stesso,
  movimento troppo breve e rilascio perso lasciano lo stato invariato.
- **App vera:** chiusura normale senza processi rimasti. Con un programma attivo compare la conferma;
  annullando, app e programma restano attivi. Il pulsante **Chiudi** della finestra di conferma non è
  stato premuto: nei test la risposta è simulata.
- **Corretto da M1:** una sessione che termina in secondo piano non prende più il focus.

Per leggere il testo del terminale, i test usano un metodo interno di GhosttyFX: aggiornando la
libreria potrebbe servire adattarli. Il codice dell'app usa solo le API pubbliche.

### Risultati di M3

88 test in tutto, nessuno saltato. La suite finale è passata in quindici esecuzioni consecutive.

- **Librerie:** senza Bouncy Castle MINA non gestisce Ed25519; basta `bcprov`. L'agent funziona senza
  `tomcat-apr`.
- **Connessioni:** 18 test su SSH e `known_hosts`. Usano server, chiavi e agent temporanei, non i file
  in `~/.ssh`. La prova con OpenSSH copre chiave, shell, ridimensionamento e codice di uscita. Password,
  MFA e jump host sono provati con il server incluso in MINA.
- **Sicurezza:** se l'host non è confermato o la sua chiave è cambiata, il server non riceve password.
  Con il jump host, ogni server riceve solo la propria.
- **Interfaccia:** conferma dell'host, password errata e poi corretta, scrittura, spostamento, seconda
  connessione con uno split, caduta del server e riconnessione.
- **Profili:** provati anche file danneggiati, salvataggi non riusciti e link simbolici.

**Errori trovati e corretti prima della consegna:**
- GhosttyFX non chiama `flush()`: i tasti non arrivavano al server.
- Il tipo di chiave noto dell'host limitava anche le chiavi dell'utente, dalla seconda connessione.
- Un thread poteva usare un pannello prima che fosse pronto, e la richiesta non compariva.
- Una richiesta comparsa mentre era attiva un'altra finestra non riceveva il focus.

**Test instabili:** durante il lavoro alcune esecuzioni sono fallite. Le cause individuate: il focus
della finestra, una corsa nel test di M1 e il gestore delle finestre, che a volte non attivava la
seconda. Per i trascinamenti simulati, la spiegazione più probabile è il mouse reale. Ora le finestre
di test ignorano mouse e tastiera reali (`IsolatedInput`): un'esecuzione con 72 eventi reali bloccati,
tra cui 14 movimenti del mouse, è passata.

### Risultati di M4

127 test in tutto, nessuno saltato. La suite finale è passata in quindici esecuzioni consecutive.

- **Cifratura:** Argon2id dà il risultato dell'RFC 9106. Modificare salt, nonce, dati cifrati o
  parametri impedisce l'apertura. Provati anche file troncati, parametri fuori limite e salvataggi non
  riusciti.
- **Password salvate:** non vengono usate per richieste come `One-time password` e `Verification code`.
- **Blocco automatico:** provato con un orologio simulato, anche dopo una lunga sospensione. Un vecchio
  timeout non può bloccare il vault appena sbloccato.
- **App vera:** provati solo avvio e chiusura. Non crea file se non si salva nulla.

**Errore presente da M1, corretto:** l'output può finire un attimo prima del programma. Tessilla poteva
quindi perdere il codice di uscita e inviare `SIGHUP` a un programma che stava terminando da solo (nel
test riportava il codice 129). Ora aspetta fino a mezzo secondo (`EndAwareStream`), anche con SSH; per
SSH il caso specifico non è stato riprodotto.

**Test instabili:** due esecuzioni su dieci erano fallite, una per l'errore sopra e una perché il
desktop non aveva ridotto a icona una finestra. Il nuovo test usa una finestra mai mostrata. Con il
vecchio codice entrambi i test falliscono nel punto previsto.

### Risultati di M5

191 test in tutto, nessuno saltato. La suite finale è passata in dieci esecuzioni consecutive.

- **Annulla (M3, corretto):** rifiutare una richiesta saltava solo quel metodo. Potevano comparire fino
  ad altre quattro richieste, e la password salvata poteva ancora essere inviata. Ora si ferma tutta la
  connessione, senza registrare errori. Il messaggio dice anche che il server potrebbe non permettere a
  root di accedere con la password.
- **Layout:** un layout con una sessione non valida non avvia nessuna shell.
- **Pacchetto:** estratto senza installarlo e avviato due volte con il proprio runtime, la seconda
  ripristinando un layout con uno split e un terminale SSH. `apt` ne simula l'installazione senza errori.
- **Trovati controllando il pacchetto:** mancavano il modulo `jdk.jfr`, richiesto da JavaFX, e le
  dipendenze GTK 3, OpenGL, Xxf86vm e Fontconfig, che `jpackage` non vede dentro i JAR.

### Risultati di M6

216 test in tutto, nessuno saltato. La suite finale è passata in dieci esecuzioni consecutive.

- **Trasferimenti e navigazione:** provati con il server di MINA e con OpenSSH. Coprono cartelle, nomi
  con accenti ed emoji, permessi, link ciclici o interrotti e conflitti.
- **Casi di errore:** server bloccato, annullamento di un file da 20 GB, connessione persa, cartella
  locale non scrivibile e server senza rinomina atomica. Il file esistente resta intatto e, se la
  connessione è attiva, non rimangono file temporanei.
- **Interfaccia:** provata accanto a un terminale SSH collegato al server di MINA, con un solo accesso.
  Le finestre di scelta e il trascinamento dal desktop sono simulati.
- **Pacchetto:** ricreato con `sshd-sftp` e la sua licenza, ma riavviato solo in M7.

### Risultati di M7

261 test in tutto, nessuno saltato. La suite è stata ripetuta dieci volte: **nove riuscite, una
fallita**. Durante quella fallita il computer aveva esaurito memoria e swap, e il kernel ha chiuso altri
programmi: l'esecuzione è durata 7 minuti invece di circa 40 secondi e il thread di JavaFX non ha
risposto in tempo. Le otto ripetizioni successive sono riuscite. Dopo l'ultima modifica (finestre
sfalsate) la suite è stata eseguita una sola volta, con esito positivo.

- **Connessioni e porte:** accessi contemporanei, server che rifiuta altre shell e porte già occupate.
  Un server ostile non può aprire canali non richiesti.
- **Importazione:** i risultati di `~/.ssh/config` sono confrontati con `ssh -G`. Vault e configurazione
  cifrata di Tabby sono provati con file creati apposta, con dati inventati; mai con file reali.
- **Finestre:** sette spostamenti fra due finestre con una shell vera, con stesso PID, testo, focus e
  dimensioni. Provati anche un tab ingrandito con tre pannelli, la chiusura di una finestra rimasta
  vuota e un menu che indica una finestra già chiusa.
- **Impostazioni (corretto):** una scorciatoia scelta dall'utente, uguale a quella di un comando nuovo,
  rendeva illeggibile tutto il file.
- **Pacchetto:** estratto e avviato senza installarlo, con cartelle temporanee. Legge il vecchio formato
  del layout e apre due finestre. Nella copia precedente all'ultima modifica, chiudendone una terminano
  solo le sue shell; con l'ultima si chiude l'app. Non sono stati provati `Ctrl+Shift+Q` e, nel
  pacchetto, l'importazione e SSH.

### Risultati di M8

304 test in tutto: 302 riusciti e 2 saltati, perché zsh e fish non sono installati. La suite finale è
passata cinque volte di seguito; poi sono cambiate solo le larghezze delle colonne. Prima, in una
esecuzione, `TerminalViewMoveTest` era fallito: la vista risultava ancora attiva dopo la fine del
processo. Da solo è passato sei volte su sei. **La causa non è nota.**

- **SCP:** gli stessi test di trasferimento usati per SFTP, con OpenSSH, più i casi specifici: avvio con
  dash e bash (anche come shell di login), testo di benvenuto, nomi con virgolette, a capo e comandi,
  link, permessi, dimensioni errate, annullamento e chiusura della shell.
- **`sudo` non è stato usato davvero:** lo sostituisce uno script che avvia un'altra shell con un'altra
  cartella e un altro ambiente. Il cambio di proprietario, che richiede root, non è stato provato; quello
  del gruppo sì, se l'utente ne ha più di uno.
- **Gestore file:** provato con il server di MINA: copia nei due versi, tasti, ordinamento, operazioni
  locali e ritorno al terminale con le stesse dimensioni. Il trascinamento fra le liste non è coperto.

### Risultati di M9

363 test in tutto: 361 riusciti e 2 saltati, perché zsh e fish non sono installati. La suite è passata
tre volte di seguito.

- **Protocolli:** ripresa, permessi, editor e sincronizzazione sono provati con SFTP e con SCP, su un
  server OpenSSH temporaneo. La sincronizzazione è provata in entrambe le direzioni.
- **Esecuzione dei dati:** riprodotta chiudendo `scp` durante l'invio di un file di prova. I test la
  verificano ora per `scp` e per `head`, usato nella ripresa.
- **Non provati:** un server reale, `sudo` vero, il cambio di proprietario (richiede root; quello del
  gruppo sì), una vera interruzione della rete, le finestre di scelta del desktop e un vero riavvio
  dopo un arresto improvviso. La ripresa è provata con una nuova connessione e il registro su disco.

### Chiusura delle connessioni

Provata con l'app vera (non il pacchetto) e un server OpenSSH temporaneo: connessioni condivise e
separate, una porta inoltrata e un programma attivo in ogni terminale.

- **Casi provati:** chiusura dell'unica finestra, uscita con due finestre, chiusura di una finestra per
  volta, `SIGTERM`, `SIGINT`, `SIGKILL`, server bloccato, host che non risponde o tace, e chiusura in otto
  momenti diversi del collegamento. Ogni volta Tessilla è terminata in circa un secondo o meno, senza
  connessioni, porte, sessioni sul server o programmi remoti rimasti.
- **Corretto:** chiudendo durante un caricamento, la connessione finiva prima della pulizia. In cinque
  prove su cinque restava una voce nel registro, e in una anche il file parziale. Ora un terminale chiuso
  tiene la connessione solo per la pulizia, **al massimo per 5 secondi** (`FileSource.hold`). Tessilla
  aspetta la chiusura anche prima di uscire. Con `SIGKILL` e simili la pulizia non è possibile.
- **Limiti:** un programma remoto che ignora la disconnessione (`nohup`, `tmux`, servizi) continua sul
  server. Se si spegne il computer o cade la rete, il server può accorgersene solo dopo i suoi timeout.

**Cronologia della shell (corretto nei test):** le shell `bash --norc` dei test accorciavano
`~/.bash_history` del vero utente a 500 righe, e quelle SSH vi aggiungevano comandi. Non riguarda l'app.
Ora i test usano solo `TestShell`, Gradle imposta `HISTFILE` vuoto e i server di prova anche. Tre test
controllano queste regole, un quarto verifica su dati inventati che il file resti identico. Con la suite
completa, l'impronta del file vero è rimasta uguale. **Ogni nuova shell o server di prova deve seguire
queste regole.**

### Controllo della memoria

Dopo mezz'ora una sessione reale occupava 1,7 GB. Era già chiusa al momento del controllo, quindi la sua
causa non è certa: le prove sono state fatte su copie separate.

- **Sblocco del vault:** dopo otto sblocchi di seguito la memoria arrivava a 1,4-2,6 GB, anche se quella
  davvero in uso era di circa 10 MB. Con 768 MB di heap si ferma a circa 810 MB e lo sblocco dura
  uguale (circa 0,4 secondi). Le opzioni di G1 per restituire la memoria non hanno avuto effetto.
- **Vault più grande ammesso:** con questo limite, una chiave da 512 MiB è stata calcolata tre volte.
- **App ferma e output continuo:** memoria stabile a circa 345 MB in 40 secondi e 590 MB in due minuti.
- **Tab:** aprendone e chiudendone 60 l'heap non cresce. Con 60.000 righe ciascuno, la memoria totale è
  passata da 637 MB (dopo 15 tab) a 681 MB (dopo 60): una piccola perdita nativa non è esclusa.
- **Non provati:** sessioni di molte ore, SSH e SFTP prolungati.

**Non ancora verificati:** le prove manuali indicate nelle tappe, l'installazione reale e Wayland. I tempi di
timeout e keepalive sono impostati, ma non provati con una rete che smette di rispondere.

## 9. Memoria dei terminali

Misurata il 05/12/2026 con `MemoryProbe`, che non fa parte della suite e si esegue a mano (il suo
commento dice come). Un terminale **fermo** costa poco: la prima apertura paga circa 85 MiB per il
motore nativo, ogni terminale in più circa 6 MiB. Il costo vero è il terminale che **scrive molto**.

| | 4 terminali attivi | dopo averli chiusi | heap riservato |
|---|---|---|---|
| Prima | 909 MiB | 908 MiB | 399 MiB |
| Dopo | 808 MiB | 645 MiB | 112 MiB |

Un terminale che scrive produce un array di byte per ogni blocco letto, e il ritmo basta a far
crescere l'heap di G1 fino a dieci volte il necessario. Senza istruzioni contrarie G1 **non lo
restituisce mai**: restava a 399 MiB con 46 MiB davvero in uso, e il sistema li conta come memoria
occupata. `RuntimeArguments.MEMORY_OPTIONS` in `build.gradle` lo corregge, e le stesse opzioni vanno
nel pacchetto:

- `-XX:MinHeapFreeRatio=20` e `-XX:MaxHeapFreeRatio=50` lasciano restringere l'heap;
- `-XX:G1PeriodicGCInterval=10000`, perché G1 restituisce memoria solo quando l'applicazione è ferma,
  e va avvisato di andare a cercarla.

Valori più aggressivi (`10`/`30`, intervallo 5 s) scendono a 817/601 MiB: una cinquantina di MiB in
più, al prezzo di più lavoro del GC proprio durante le raffiche di output. Non sembra uno scambio
conveniente per un terminale.

**Resta aperto.** Dei circa 400 MiB che un terminale attivo aggiunge, solo una parte è heap: il resto
è memoria anonima nativa di GhosttyFX, che non torna al sistema alla chiusura del terminale ma viene
riusata dai terminali successivi (il totale si ferma, non cresce all'infinito). Attribuirla richiede
strumenti nativi e riguarda una libreria di terze parti. Lo scrollback di Ghostty è limitato a 10 MB
per terminale e le immagini Kitty a 128 MB, quindi non sono loro.

### Quello che Tessilla avvia

Il monitor di GNOME somma l'applicazione con i suoi figli, quindi la riga «Tessilla» non è la JVM.
Misurato il 05/12/2026 su un albero da 2621 MiB, con il pannello AI e un tab AI aperti:

| | |
|---|---|
| Tessilla, la JVM | **765 MiB** |
| 2 × `claude` | 606 MiB |
| 2 × MCP `chrome-devtools` | 311 MiB |
| 2 × `MainThread` | 300 MiB |
| 3 × `npm exec chrome` | 278 MiB |
| il resto (shell, `htop`, ssh) | ~360 MiB |

Il 71% sono processi figli, e quasi tutti non servivano: Claude Code univa la configurazione MCP di
Tessilla, che contiene solo il suo server, a **quella globale dell'utente**, e avviava anche i server
che non c'entrano nulla con una sessione SSH — uno dei quali apre un browser. Tessilla passa ora
`--strict-mcp-config`, quindi ogni conversazione avvia solo il server di Tessilla. Sul computer
dell'autore erano circa 400 MiB per conversazione.

In `htop` la JVM compare come molte righe con lo stesso `RES`: sono i suoi 121 thread, non processi
distinti. Sommarle non ha senso.

## 10. Decisioni confermate il 30/11/2026

| # | Domanda | Decisione |
|---|---|---|
| 1 | Va bene il nome Tessilla? | Sì |
| 2 | Quali sistemi nella prima versione? | Solo Linux x86_64 |
| 3 | Va bene usare le preview, che legano l'app a JDK 27? | Sì, in pochi punti |
| 4 | Dove salvare i segreti? | Vault con password principale; portachiavi di sistema più avanti |
| 5 | "Spostare le finestre" include il distacco in un'altra finestra del desktop? | All'inizio no; richiesto dopo M6 (vedi M7) |
| 6 | Uno split apre una nuova sessione o duplica quella attuale? | Nuova sessione con lo stesso profilo; per SSH si riusa la connessione, se possibile (da M7) |
| 7 | Servono subito SFTP, port forwarding o l'importazione da Tabby? | No; richiesti in seguito (vedi M6 e M7) |

## Fonti

- Tabby: `HACKING.md` e i sorgenti in `tabby/` (`splitTab.component.ts`, `app.service.ts`,
  `vault.service.ts`, `tabby-ssh/src`, `tabby-local/src/session.ts`)
- [Quarkus FX](https://docs.quarkiverse.io/quarkus-fx/dev/index.html) (valutato e non usato)
- [Compatibilità di Gradle](https://docs.gradle.org/9.9.0/userguide/compatibility.html)
- [Java 27 su InfoQ](https://www.infoq.com/news/2026/09/java27-released/)
- [Note di JavaFX 27](https://github.com/openjdk/jfx/blob/jfx27/doc-files/release-notes-27.md)
- [GhosttyFX](https://github.com/vlaaad/ghosttyfx)
- [JediTermFX](https://github.com/techsenger/jeditermfx)
- [pty4j](https://github.com/JetBrains/pty4j)
- [Apache MINA SSHD](https://github.com/apache/mina-sshd)
