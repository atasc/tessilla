# Revisione del codice: duplicazioni, codice morto e punti non ottimizzati

Analisi di `src/` al 05/12/2026, su 161 commit, versione `0.24.0-SNAPSHOT`.
Dimensioni: **33.483 righe** in `src/main/java` (215 file), **21.788 righe** in `src/test/java` (112 file).
`tabby/` è escluso perché è solo materiale di consultazione, non tracciato da Git.

Stato di partenza verificato: `./gradlew compileJava compileTestJava` passa.

> **Fatto il 05/12/2026:** tutte le voci D, C1, M1, O1 e O2, sul ramo `claude/code-cleanup`.
> 757 test, 0 fallimenti (2 salti ambientali: `zsh` e `fish` non installati).
> **M2** e **M3** decise e fatte il 05/12/2026. Resta solo la segnalazione **O4**, che non raccomando.

## Quadro d'insieme

Il codice è in buone condizioni. Non ci sono TODO, FIXME o `@Deprecated`, non ci sono classi morte,
le 1158 chiavi di `messages_en.properties` e `messages_it.properties` coincidono **esattamente** e
sono **tutte** usate, nessuna classe CSS è orfana (le 4 che sembrano tali — `label`, `tab-pane`,
`text-input`, `context-menu` — sono classi di JavaFX), e le chiamate bloccanti sono tutte fuori dal
thread JavaFX dove ho controllato (`LocalFilesPane.open`, `TerminalPane.browse`). Niente dipendenze
Gradle non usate.

Quello che resta è concentrato in quattro punti: gli **aiutanti di costruzione dei moduli nella UI**,
il **salvataggio su file JSON**, la **macchina a coda fra output del programma e schermo**, e gli
**aiutanti dei test**. In tutto sono circa **450-500 righe** che possono sparire senza cambiare
comportamento. Ci sono poi due classi diventate troppo grandi e una piccola incoerenza che può
diventare un difetto.

Ogni voce è numerata: approva per numero (per esempio «fai D1, D2 e O1»).

---

## D · Duplicazioni

### D1 · ✅ *fatto* — Aiutanti di costruzione dei moduli, copiati in 12 classi della UI — *il caso più grande*

Gli stessi metodi privati `static` sono ripetuti, molti dei quali **identici byte per byte**:

| Metodo | Copie | File |
|---|---|---|
| `button(String text, String id, Runnable action)` | **12** (tutte identiche) | `SyncPane`, `CredentialsPane`, `ImportPane`, `EditorsPane`, `McpPane`, `CloudPane`, `HostsPane`, `BackupPane`, `TextEditorPane`, `ColorsPane`, `ForwardsPane`, `SettingsPane` |
| `wrapped(String text)` | **7** (5 identiche) | `CloudPane`, `McpPane`, `WindowFileDialogs`, `ImportPane`, `EditorsPane`, `BackupPane`, `ForwardsPane` |
| `title(String text)` | **5** (tutte identiche) | `CredentialsPane`, `ImportPane`, `EditorsPane`, `BackupPane`, `SettingsPane` |
| `row(GridPane form, String text, Node field)` | **4** (tutte identiche) | `CloudPane`, `McpPane`, `EditorsPane`, `SettingsPane` |
| `spacer()` | **4** (tutte identiche) | `CredentialsPane`, `HostsPane`, `EditorsPane`, `ColorsPane` |
| `buttons(Node... nodes)` | **3** (tutte identiche) | `ImportPane`, `CredentialsPane`, `BackupPane` |
| `form()` | **2** (identiche) | `EditorsPane`, `SettingsPane` |

Le divergenze sono già cominciate, e sono il motivo per cui conviene intervenire adesso:
`WindowFileDialogs.wrapped` aggiunge `setMaxWidth(520)`, `EditorsPane.wrapped` scrive
`Region.USE_PREF_SIZE` invece di `USE_PREF_SIZE` importato. Sono differenze innocue oggi, ma mostrano
che le sette copie non cambiano più insieme.

**Proposta.** Una classe `app.tessilla.ui.Forms` (accanto a `Icons`, che fa già esattamente questo per
i pulsanti con icona) con `button`, `wrapped(text)`, `wrapped(text, maxWidth)`, `title`, `row`,
`spacer`, `buttons`, `form`. Circa **170 righe in meno** e un solo posto dove cambiare l'aspetto dei
moduli. È il cambiamento con il miglior rapporto fra beneficio e rischio: sono metodi puri di
costruzione, senza stato, e i test della UI li coprono già indirettamente.

### D2 · ✅ *fatto* — `attempt(Action)` in `CloudPane` e `HostsPane`

`CloudPane.java:214-228` e `HostsPane.java:471-485`: interfaccia `Action` e metodo `attempt` identici,
cambiano solo il messaggio di log e la chiave i18n.

**Proposta.** Spostare in `Forms` (o in `Messages`) come
`attempt(Label error, String logMessage, String key, Action action)`. ~13 righe in meno.

### D3 · ✅ *fatto* — Il modello «file JSON con versione» ripetuto in 8 classi

`CollapsedGroups`, `HostShortcuts`, `LastFolder`, `Places`, `PartialFiles`, `QuickUnlock`,
`LayoutStore` (e in parte `ProfileStore`) hanno tutte la stessa struttura:

```java
private static final int VERSION = 1;
private static final long MAX_FILE_BYTES = ...;
private final JsonMapper json = JsonMapper.builder()... .build();
private record Contents(int version, ...) {}

private void load() {
    if (!Files.exists(file)) return;
    try {
        if (Files.size(file) > MAX_FILE_BYTES) throw new IOException("File too large");
        var contents = json.readValue(Files.readAllBytes(file), Contents.class);
        if (contents == null || contents.version() != VERSION || ...) {
            throw new IOException("Unsupported version or contents");
        }
        ...
    } catch (IOException | JacksonException e) {
        LOG.warn("Ignoring ...: {}", e.getClass().getSimpleName());
    }
}

private void save() {
    try {
        PrivateFile.replace(file, json.writeValueAsBytes(new Contents(VERSION, ...)));
    } catch (IOException e) {
        LOG.warn("Could not save ...: {}", e.getClass().getSimpleName());
    }
}
```

Le stringhe `"File too large"` e `"Unsupported version or contents"` compaiono **6 volte ciascuna**,
ognuna con il proprio `MAX_FILE_BYTES` scelto a mano (64 KiB, 1 MiB, 4 MiB, 5 MiB, 16 MiB).

E ci sono **15 configurazioni separate di `JsonMapper`** in `src/main`, in **6 varianti diverse** che
differiscono per caso e non per scelta:

| Classe | INDENT | UNKNOWN_PROPS | TRAILING_TOKENS | NULL_FOR_PRIMITIVES | MISSING_CREATOR |
|---|---|---|---|---|---|
| `SettingsStore` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `VaultFile`, `Backup`, `SyncStore` | ✓ | ✓ | ✓ | ✓ | — |
| `ProfileStore`, `Places` | ✓ | ✓ | ✓ | — | — |
| `LastFolder`, `QuickUnlock`, `LayoutStore`, `HostShortcuts`, `CollapsedGroups` | ✓ | ✓ | — | ✓ | — |
| `PartialFiles` | — | ✓ | — | ✓ | — |
| `McpSettings` | ✓ | — | ✓ | — | — |

Non c'è motivo per cui `ProfileStore` non controlli i null sui tipi primitivi e `CollapsedGroups` non
controlli i token in eccesso. Sei di questi `JsonMapper` sono inoltre campi **di istanza** anziché
`static final`: `JsonMapper` è thread-safe e costoso da costruire, quindi è uno spreco per nulla.

**Proposta, in due passi indipendenti:**
- **D3a** (piccolo, sicuro): una sola costante `app.tessilla.storage.Json` con il `JsonMapper`
  condiviso, nella variante più severa (quella di `SettingsStore`), e i 15 campi sostituiti dal
  riferimento. Da verificare caso per caso che nessun file esistente diventi illeggibile: alzare la
  severità può rifiutare file che oggi si leggono. Per questo propongo di tenerlo separato da D3b.
- **D3b** (più grande): un `JsonStateFile<T>` in `app.tessilla.storage` che incapsula limite di
  dimensione, lettura, controllo della versione, log e `PrivateFile.replace`. Toglie circa **100-120
  righe** e rende impossibile dimenticare un controllo in una classe nuova.

### D4 · ✅ *fatto* — La coda fra output e schermo, scritta due volte

`ProgramOutput.Stream` (`ProgramOutput.java:125-200`) e `SudoPasswordOffer.Output`
(`SudoPasswordOffer.java:175-240`) sono la stessa macchina, scritta due volte: l'interfaccia sealed
`Item` con `Data`/`Failure`/fine, il thread che copia con buffer da 16 KiB e lo stesso
`try/catch InterruptedIOException/catch IOException`, e `read`, `read(byte[],int,int)`, `available`,
`take` praticamente uguali (`take()` è identico riga per riga in entrambe).

**Proposta.** Estrarre in `app.tessilla.terminal` un `QueuedStream` (coda + thread copiatore +
`InputStream` che legge dalla coda), con un gancio per chi deve ispezionare o modificare i byte di
passaggio. Circa **55 righe in meno**, e soprattutto un solo posto dove sta la logica di terminazione
e interruzione, che è la parte delicata.

### D5 · ✅ *fatto* — Delega di `Terminal` ripetuta

`FinalMessage.java:38-55` e `ProgramOutput.java:74-91` ripetono le stesse quattro deleghe
(`input()`, `resize` nelle due forme, `close()`).

**Proposta.** Un'interfaccia `DelegatingTerminal` con metodi `default` che delegano a un
`terminal()` astratto. ~20 righe in meno. Da fare insieme a D4, che tocca gli stessi file.

### D6 · ✅ *fatto* — Espansione della tilde scritta quattro volte

`System.getProperty("user.home")` compare **15 volte** e la logica di `~` è scritta quattro volte, con
semantiche che **già divergono**:

| Punto | Comportamento |
|---|---|
| `LocalFilesPane.java:270` | `~` e `~/` |
| `FavoritesEditor.java:123-124` | `~` e `~/` |
| `TessillaTools.java:1079` | `~` e `~/` |
| `HostProfile.java:146` | **solo** `~/` |

`LocalFilesPane` ha anche un `home()` privato (riga 263) e poi, nel metodo subito dopo, scrive di nuovo
`System.getProperty("user.home")` a mano.

**Proposta.** `UserDirectories.home()` e `UserDirectories.expandTilde(String)`, usati da tutti e
quattro. Poche righe risparmiate, ma una regola sola invece di quattro che possono separarsi ancora.

### D7 · ✅ *fatto* — `findExisting` identico nelle due implementazioni di `FileSource`

`SftpFiles.java:100-106` e `ShellFiles.java:274-280`: lo stesso ciclo di suddivisione in blocchi, cambia
solo il nome della costante (`MAX_REQUESTS` / `MAX_NAMES`).

**Proposta.** Metodo `default` in `FileSource`, con la dimensione del blocco come metodo da
implementare. ~8 righe in meno.

### D8 · ✅ *fatto* — Raggruppamento degli host per gruppo, scritto due volte

`HostsPane.java:231` e `ConnectionsMenu.java:72` fanno lo stesso
`computeIfAbsent(host.group().toLowerCase(Locale.ROOT), …)` seguito da `getFirst().group()` per il nome
visibile. È **logica di dominio** in due classi della UI: se cambia la regola di ordinamento o di
confronto fra gruppi, va cambiata in due posti.

**Proposta.** Uno `static byGroup(List<HostProfile>)` in `HostProfile` o in `SessionCatalog`.

### D9 · ✅ *fatto* — Aiutanti dei test, copiati in 15 file

| Metodo | Copie |
|---|---|
| `static void run(Runnable)` | **15** |
| `static <T> T get(Callable<T>)` | **8** |
| `static void await(String problem, Callable<Boolean>)` | **3** con la stessa forma (`FileActionsTest`, `HostsPaneTest`, `FilesPaneTest`), ma `FileActionsTest` aspetta 15 s e le altre due 10 s |

Sono involucri intorno a `Fx.call`, e `Fx` è già la classe fatta per questo.

**Proposta.** Aggiungere `Fx.run`, `Fx.get` e `Fx.await` e togliere le copie: circa **150 righe in meno
nei test**, e un comportamento uniforme su timeout e gestione delle eccezioni (oggi ogni copia
decide da sé se avvolgere in `IllegalStateException`).

### D10 · ✅ *fatto* — Opzioni di `jpackage` ripetute in `build.gradle`

Per Windows c'è già la chiusura `windowsOptions(type)` (riga 457), ma `packageDeb` (riga 313) e
`packageMac` (riga 376) ripetono lo stesso blocco: la risoluzione di `runtimeJdk` (tre volte
identica), `--add-modules`, `--jlink-options` e le cinque `--java-options`, verbatim in tre punti.

**Proposta.** Una chiusura `jpackageOptions(type, name)` usata da tutti e tre i compiti, con solo le
opzioni specifiche della piattaforma aggiunte dopo. ~40 righe in meno, e nessun rischio che una
`--java-options` nuova finisca in due pacchetti su tre.

---

## M · Codice morto o obsoleto

### M1 · ✅ *fatto* — `FilesPane.setSyncBrowsing` non è usato da nessuno

`src/main/java/app/tessilla/ui/FilesPane.java:588`. Il suo gemello `isSyncBrowsing()` è usato dai test;
il setter non è chiamato né dal codice né dai test. **Da togliere** (4 righe).

È l'unico metodo morto che ho trovato: a parte i costruttori privati delle classi di utilità, tutto
il resto è raggiungibile.

### M2 · ✅ *fatto* — Compatibilità con la versione 1 di `layout.json`

`LayoutStore.java:32` tiene `SINGLE_WINDOW_VERSION = 1` e il ramo di lettura alla riga 73. Il formato
v1 è stato introdotto e sostituito da v2 **nello stesso lavoro mai distribuito** (il commit `c566505`,
che aggiunge le più finestre): non esistono tag, la versione è `0.24.0-SNAPSHOT`, quindi nessun utente
può avere un `layout.json` di versione 1 — tranne te, sul computer di sviluppo.

`PIANO.md` dice espressamente «i file creati in M3 restano leggibili» per i **profili**, e quella
scelta va rispettata; per la disposizione delle finestre non c'è una promessa simile, e il file è
rigenerabile.

**Fatto.** Tolto il ramo v1. Il campo `workspace` del record esisteva solo per quel formato, ma i
file v2 su disco contengono `"workspace": null`, che `FAIL_ON_UNKNOWN_PROPERTIES` rifiuterebbe: il
formato è quindi passato alla **versione 3**, senza quel campo. I file v1 e v2 vengono ignorati come
qualunque file illeggibile, quindi al primo avvio la disposizione delle finestre si perde una volta
e si ricostruisce riaprendo i tab.

### M3 · ✅ *fatto* — `.github/modernize/java-upgrade/` — residuo di un altro strumento

Contiene gli script di un agente «Java upgrade» (`recordToolUse.sh`, `recordToolUse.ps1`) e un
`.gitignore` con `**/*`. **Non è tracciato da Git** e non è riferito da nulla nel progetto.
Cancellabile senza conseguenze, se non lo stai usando.

---

## O · Punti non ottimizzati

Nessuno di questi è un problema misurabile oggi; sono sprechi evidenti leggendo il codice, con una
correzione breve e a rischio nullo.

### O1 · ✅ *fatto* — `KnownHosts`: una `Pattern` compilata per ogni nome di ogni riga

`KnownHosts.java:87-97`: `matches(pattern, address)` costruisce un'espressione regolare e chiama
`Pattern.compile` **per ogni nome di ogni riga** di `known_hosts`, a ogni connessione. Con un
`known_hosts` di qualche centinaio di righe sono centinaia di compilazioni, e la **quasi totalità dei
nomi non ha caratteri jolly**. Inoltre itera i caratteri con `pattern.split("")`, che alloca un array
di stringhe da un carattere, e applica `Pattern.quote` a ognuno, generando `\Q…\E` ripetuti.

**Proposta.** Se il nome non contiene `*` né `?`, rispondere con `equalsIgnoreCase` senza compilare
nulla; altrimenti costruire l'espressione con `charAt` invece di `split("")`. Comportamento
identico, nessuna compilazione nel caso normale.

### O2 · ✅ *fatto* — `FolderComparison`: una lista e uno stream per ogni percorso, anche quando non servono

`FolderComparison.java:150`:

```java
if (untouched.contains(path) || parents(path).stream().anyMatch(untouched::contains)) {
```

`parents(path)` alloca un `ArrayList` (più lo stream) **per ogni percorso del confronto**, anche quando
`untouched` è vuoto — ed è vuoto nel caso normale, perché raccoglie solo link simbolici, file speciali
e file parziali. Su una sincronizzazione di decine di migliaia di file sono decine di migliaia di
allocazioni per nulla.

**Proposta.** Anteporre `!untouched.isEmpty() &&` alla seconda condizione. Una riga, comportamento
identico.

### O3 · 6 `JsonMapper` come campi di istanza

Vedi D3: `LastFolder`, `QuickUnlock`, `LayoutStore`, `HostShortcuts`, `CollapsedGroups`, `Places`,
`PartialFiles` costruiscono un `JsonMapper` per ogni oggetto. È thread-safe e pensato per essere
condiviso. Si risolve da sé con D3a.

### O4 · `Texts.tr` passa da `Properties`, cioè da `Hashtable` sincronizzata

`Texts.java:19`: `texts` è un `Properties`, quindi ogni `tr()` prende un lock. In pratica è
irrilevante (le chiamate sono sul thread JavaFX e non contese), ma `load()` potrebbe restituire una
`Map<String, String>` immutabile e `tr` diventerebbe senza lock. **Lo segnalo per completezza, non lo
raccomando**: il guadagno non è misurabile e il codice attuale è corretto.

---

## C · Una incoerenza da correggere

### C1 · ✅ *fatto* — `save()` che non cattura `JacksonException` — possibile eccezione non gestita

In Jackson 3 `tools.jackson.core.JacksonException` **estende `RuntimeException`** (verificato con
`javap` su `jackson-core-3.1.8.jar`), non più `IOException` come in Jackson 2. Di conseguenza:

- `LayoutStore.save` cattura correttamente `IOException | JacksonException`;
- `CollapsedGroups.save` (riga 90), `LastFolder.save` e `QuickUnlock.save` catturano **solo
  `IOException`**.

In quelle tre, un errore di serializzazione non viene registrato nel log ma risale fino al chiamante.
Per `CollapsedGroups.set`, chiamato da un gestore di eventi della UI, finirebbe nel gestore di
eccezioni di JavaFX: l'utente vedrebbe l'interfaccia fare nulla senza spiegazioni. La probabilità è
bassa (sono record di dati semplici), ma la classe dichiara nel Javadoc «un salvataggio non riuscito
viene dimenticato quando il processo termina», e oggi non è vero in tre casi su quattro.

**Proposta.** Allineare le tre a `LayoutStore`. Tre righe. Si risolve anche da sé con D3b.

---

## Riepilogo e ordine che propongo

| # | Intervento | Righe | Rischio |
|---|---|---|---|
| D1 | `Forms` per gli aiutanti della UI | −170 | basso |
| D9 | `Fx.run`/`get`/`await` nei test | −150 | basso |
| D3b | `JsonStateFile<T>` | −110 | medio |
| D4+D5 | `QueuedStream` e `DelegatingTerminal` | −75 | medio |
| D10 | `jpackageOptions` in `build.gradle` | −40 | basso |
| D2, D6, D7, D8 | duplicazioni minori | −35 | basso |
| D3a | un solo `JsonMapper` | −30 | **da verificare** (vedi D3a) |
| M1, M2, M3 | codice morto e residui | −10 | basso |
| O1, O2, C1 | ottimizzazioni e incoerenza | ±0 | basso |

**Ordine consigliato.** Prima **C1** (è l'unica cosa che somiglia a un difetto), poi **M1** e **O1 O2**
(brevi e isolati), poi **D1** e **D9** (il guadagno maggiore con il rischio minore), poi **D2 D6 D7 D8
D10**, e infine **D3** e **D4 D5**, che sono i due interventi strutturali e meritano un commit per
ciascuno. **M2** e **D3a** aspettano una tua decisione.

---

## S · Due osservazioni strutturali, senza proposta

Non le propongo come lavoro: cambiarle è una riscrittura, non una pulizia. Le segnalo perché sono il
punto dove la prossima funzione costerà più del dovuto.

### S1 · `FilesPane` è diventata una classe-mondo

**1283 righe, ~45 campi, ~98 metodi.** Tiene insieme la lista remota, la lista locale, la coda dei
trasferimenti, la navigazione sincronizzata, le scorciatoie da tastiera, il menu contestuale, gli
attributi dei file e l'apertura degli editor. È il file più grande del progetto e quello con più
campi: ogni funzione nuova ne allarga lo stato condiviso.

Per confronto, le altre grandi: `TerminalPane` 1022 righe/~25 campi, `WorkspaceView` 971/~24,
`ShellFiles` 937/~18, `TessillaTools` 1117/~9 (ma lì 121 righe sono la lista dichiarativa degli
strumenti MCP, che va benissimo com'è).

Se un giorno la dividi, i confini che si vedono dal codice sono: la coda e la riga dei trasferimenti
(già quasi separate, `createRow`/`updateTransfers`), e la navigazione sincronizzata (`setSyncBrowsing`,
`followRemote`, `followLocal`, che hanno già `SyncedBrowsing` come logica pura fuori dalla UI).

### S2 · `TessillaApp` come punto di cablaggio

**780 righe, ~37 campi.** `PIANO.md` dice «`TessillaApp` crea i servizi e li passa nei costruttori», e
così è: non è un difetto, è la scelta dichiarata. Ma 37 campi significa che aggiungere un servizio
tocca sempre lo stesso file. Da tenere d'occhio, non da cambiare adesso.
