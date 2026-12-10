# Tessilla: piano del sistema di plugin

Obiettivo: permettere di estendere Tessilla con plugin, e portare il pannello AI (Claude) fuori dal
core come primo plugin, caricato con lo stesso meccanismo dei plugin esterni.

## 1. Come funziona in Tabby

Riferimenti nella cartella `tabby/` (solo consultazione).

| Tema | Tabby | Scelta per Tessilla |
|---|---|---|
| Formato | Pacchetto npm `tabby-*` con keyword `tabby-plugin`, che esporta un `NgModule` (`app/src/plugins.ts`) | JAR con un'implementazione di `TessillaPlugin` e il descrittore `META-INF/tessilla-plugin.properties` (id, nome, versione, versione dell'API, classe). Lo stesso file vale per i plugin integrati sul classpath, anche come cartella di classi |
| Ricerca | Cartella dei plugin integrati, `node_modules` dell'app, `<userData>/plugins`, variabile `TABBY_PLUGINS`; integrati prima, poi per nome | Classpath dell'app (integrati), poi `UserDirectories.data()/plugins/*.jar`, poi le cartelle di `TESSILLA_PLUGINS` (sviluppo). Un id già trovato vince |
| Punti di estensione | Classi astratte registrate come *multi provider* Angular: `ToolbarButtonProvider`, `HotkeyProvider`, `ConfigProvider`, `TabRecoveryProvider`, `SettingsTabProvider`, `ProfileProvider`, `CommandProvider`… (`tabby-core/src/api/`) | Interfacce Java nel modulo `tessilla-plugin-api`, registrate da `start(PluginContext)`; nessun framework di DI, come nel resto di Tessilla |
| Accesso al core | DI Angular: il plugin inietta qualsiasi servizio (`AppService`, `ConfigService`, `VaultService`…) | Il `PluginContext` espone solo facciate stabili. Il resto del core non è API |
| Configurazione | `ConfigProvider.defaults`, unito al YAML dell'utente (`config.service.ts`) | Un file JSON per plugin in `UserDirectories.config()/plugins/<id>.json`, letto e scritto dal plugin tramite il contesto |
| Attivazione | `pluginBlacklist` nella configurazione; core e plugin manager non disattivabili; riavvio obbligatorio | Elenco dei disattivati in `config()/plugins.json`, separato dalle preferenze; riavvio obbligatorio (niente caricamento a caldo) |
| Installazione | Plugin manager che cerca e installa da npm (Arborist) | Prima versione: installazione da un file `.jar` locale e rimozione. Un catalogo online è fuori da questo piano |
| Errori | Se l'avvio fallisce, ripartenza in *safe mode* con i soli integrati | Ogni plugin parte isolato da `try/catch`: se fallisce viene saltato e segnalato. Opzione `--safe-mode` che carica solo gli integrati |
| Sicurezza | Nessun isolamento: i plugin hanno accesso completo a Node, vault e configurazione | Uguale (Java non ha più un SecurityManager). Va detto chiaramente all'installazione: un plugin ha gli stessi permessi di Tessilla |
| Compatibilità | Nessun controllo: `peerDependencies: "*"` | Controllo della versione **maggiore** dell'API al caricamento; un plugin incompatibile viene saltato con un messaggio |

## 2. Architettura

### Moduli Gradle

```
tessilla-fx/                 applicazione (progetto radice, come oggi)
  plugin-api/               tessilla-plugin-api: solo interfacce e record, nessuna dipendenza dal core
  plugins/assistant/        il plugin AI; dipende da plugin-api, non dal core
```

L'applicazione dipende da `plugin-api` (`implementation`) e da `plugins/assistant` solo a runtime
(`runtimeOnly`): il core non può importare classi del plugin, e il compilatore fa rispettare il
confine. Solo i test (`testImplementation`) vedono le classi del plugin. Le librerie già presenti nell'app (JavaFX, Jackson, Ikonli, SLF4J) sono condivise e i plugin
le dichiarano `compileOnly`.

### Caricamento (`app.tessilla.plugin`)

- `PluginLoader`: trova i descrittori dei plugin integrati sul classpath dell'app e quelli esterni
  in JAR o cartelle di classi; carica gli esterni con un `URLClassLoader` per plugin, figlio del class loader dell'app (parent-first: API e
  librerie condivise sono uniche, come il `require` modificato di Tabby).
- `PluginDescriptor`: id, nome, versione, versione dell'API, integrato o no, origine (JAR).
- `PluginHost`: filtra i disattivati e gli incompatibili, ordina (integrati prima, poi per id),
  chiama `start`, raccoglie i contributi, chiama `stop` alla chiusura. Tiene l'elenco degli errori per
  la pagina dei plugin.

### API (`app.tessilla.plugin.api`)

```java
public interface TessillaPlugin {
    void start(PluginContext context) throws Exception;
    default void stop() throws Exception {}
}

public interface PluginContext {
    PluginInfo plugin();
    Texts texts();                 // tessilla-plugin/<id>/messages_<lingua>.properties nel JAR
    PluginStore store();           // cartelle config, state e cache del plugin
    Commands commands();           // comandi con scorciatoia, eseguiti in una finestra
    Toolbar toolbar();             // pulsante di un comando nella barra dei tab
    Sessions sessions();           // tab da riaprire dopo il riavvio
    SettingsPages settings();      // pagine della finestra delle impostazioni
    Windows windows();             // finestre principali (AppWindow)
    Dialogs dialogs();             // confirm, showError, tema per le finestre del plugin
}

public interface AppWindow {
    Stage stage();
    Optional<Node> sidePanel();
    void setSidePanel(Node panel); // null lo nasconde senza chiuderlo
    Optional<String> focusedTitle();
    Tab openTab(Program program);  // un programma locale in un terminale
    Registration onClose(Runnable action);
}
```

Corrispondenze con Tabby: `Commands` ≈ `HotkeyProvider` + `CommandProvider`, `Toolbar` ≈
`ToolbarButtonProvider`, `Sessions` ≈ `TabRecoveryProvider`, `SettingsPages` ≈
`SettingsTabProvider`, `PluginStore` ≈ `ConfigProvider`. Il pannello laterale non ha un registro
proprio: il plugin lo crea per ogni `AppWindow` e lo chiude in `onClose`. Ogni registrazione
restituisce una `Registration`; si registra solo dentro `start`, e se `start` fallisce tutto viene
tolto. `AssistantServer` (§4) arriva con la fase P4.

## 3. Modifiche al core per renderlo estendibile

1. **Comandi.** `Command` non è più un `enum` ma una classe con le stesse costanti e un registro: i
   comandi dei plugin (`"<plugin>.<nome>"`) si aggiungono dopo quelli del core. I plugin partono prima
   della lettura delle impostazioni, così le loro scorciatoie vengono lette. Le scorciatoie di plugin
   non caricati restano nel file. Migrazione (P4): la scorciatoia salvata come `CLAUDE` diventa
   `assistant.toggle`.
2. **Barra dei tab.** `WorkspaceView.addIconCommand` esiste già; il `PluginHost` lo chiama per ogni
   finestra aperta, anche per quelle aperte dopo (`openWindow`).
3. **Pannello laterale.** `WorkspaceView.setSidePanel` esiste già e `AppWindow` lo espone; il plugin
   tiene i suoi pannelli per finestra e li chiude con `onClose` (oggi `claudePanes` in `TessillaApp`).
   Se ne vede uno alla volta.
4. **Ripristino dei tab.** `TessillaApp.restore(key)` chiede prima ai plugin. Un tab salvato che nessuno
   conosce (plugin disattivato) resta al suo posto con un messaggio e torna con il plugin, invece di
   far perdere l'intera finestra salvata.
5. **Impostazioni.** `SettingsTabs.addAssistants` diventa generico (`addPage(titolo, nodo)`), con
   apertura e chiusura legate alla finestra delle impostazioni.
6. **Testi.** `Texts.tr` resta per il core; ogni plugin ha i suoi file di testi, con la lingua scelta
   all'avvio. I test che cercano chiavi mancanti si estendono ai plugin.
7. **Backup e sincronizzazione.** I file in `config()/plugins/` entrano nel backup; la
   sincronizzazione si decide in seguito.

## 4. Il pannello AI come plugin

### Cosa si sposta in `plugins/assistant`

| Oggi | Note |
|---|---|
| `ui/ClaudePane` (+ `claude-pane.css`) | Pannello laterale |
| `ui/MarkdownView` | Usato solo dal pannello |
| `mcp/ClaudeChat` | Conversazione con Claude Code in JSON |
| `mcp/ClaudeCode` | Claude Code in un tab, accesso (sign-in), chiave di ripristino `claude` |
| `TextHistory.forClaude()` | `state()/plugins/assistant/history.json`, scritto con `PluginStore.writePrivately`; al primo avvio il plugin vi sposta `claude-history.json` e cancella le vecchie configurazioni con il token |
| In `TessillaApp`: `toggleClaude`, `claudePanes`, `signIn`, `offerServer`, `hostName`, il pulsante "✦" | Codice di avvio del plugin |
| Testi `claudePane.*`, `claudeCode.*`, `command.claude` | `tessilla-plugin/assistant/messages_*.properties`; `command.claude` diventa `command.toggle` |
| `ClaudePaneTest`, `MarkdownViewTest`, `ClaudeChatTest`, `ClaudeCodeTest` | Package `app.tessilla.assistant`, ma nei test del progetto principale, che hanno già gli aiuti per JavaFX e lo schermo virtuale |

### Cosa resta nel core

**Decisione (07/12/2026):** il server MCP resta nel core.

Il server MCP (`McpService`, `McpHttpServer`, `McpProtocol`, `TessillaTools`, `TerminalTools`,
`AssistantTerminals`, la pagina "Assistenti" e la finestra delle attività). È un'interfaccia per
qualsiasi assistente esterno, anche senza il pannello, e `TessillaTools` usa a fondo SSH, file e
vault: portarlo fuori richiederebbe di esporre quasi tutto il core come API. Il plugin lo usa tramite
`AssistantServer`:

```java
public interface AssistantServer {
    Optional<Server> running();          // oggi ClaudeCode.Server: url, token, panelToken, otherServers
    boolean enabled();
    void enable() throws IOException;    // oggi in offerServer
    String problem();
    void showActivity();
    Optional<String> hostName(String id);
}
```

In un secondo momento si può aggiungere un punto di estensione `McpToolProvider`, perché anche i
plugin offrano strumenti agli assistenti.

### Risultato atteso

Con il plugin disattivato: nessun pulsante "✦", nessuna scorciatoia `Ctrl+Shift+B`, i tab Claude
salvati non vengono riaperti (vengono saltati con un avviso nel log), il server MCP funziona come
prima. Con il plugin attivo il comportamento è identico a oggi.

## 5. Pagina "Plugin" nelle impostazioni

- Elenco: nome, versione, integrato/esterno, stato (attivo, disattivato, incompatibile, errore con
  il messaggio).
- Attiva/disattiva (salvato in `config()/plugins.json`); l'API e il core non sono plugin, quindi non serve
  un elenco `FORCE_ENABLE`.
- "Installa da file…": copia il JAR in `data()/plugins/`, dopo aver letto il manifest e mostrato
  l'avviso sui permessi. "Rimuovi" per i plugin esterni.
- Ogni modifica chiede il riavvio, come in Tabby.

Come è stata fatta (P5): `PluginManager` nel core e `PluginsPane` nella finestra delle impostazioni,
scheda "Plugin" dopo "Claude" e prima delle pagine dei plugin.

- L'elenco è quello dell'avvio e non cambia: un plugin disattivato resta "In esecuzione" fino al
  riavvio, uno rimosso diventa "Rimosso: sparisce al prossimo avvio".
- Non si possono attivare o disattivare i plugin con un descrittore non valido o doppioni (non hanno
  un id loro). Anche i plugin integrati, come Claude, si possono disattivare.
- "Rimuovi" solo per i JAR dentro `data()/plugins/`: quelli indicati da `TESSILLA_PLUGINS` sono di chi
  li ha messi lì, e restano.
- L'installazione legge il descrittore senza caricare nulla, rifiuta l'id di un plugin integrato,
  un'API diversa, classi preview o per un Java più recente; poi chiede conferma (dicendo se sostituisce
  una versione installata) e copia il JAR in `data()/plugins/<id>.jar` passando da un file temporaneo.
  Un plugin che era disattivato torna attivo quando lo si installa di nuovo.
- Se `plugins.json` non si legge, la pagina mostra l'elenco ma non permette modifiche.

Come è stata fatta la P6: documentazione per chi scrive plugin in `docs/PLUGIN.md` (in inglese, come
il README), plugin di esempio in `examples/hello` (comando con scorciatoia `Ctrl+Alt+H`, pulsante
"☺", pannello laterale, pagina delle impostazioni, testi in italiano e inglese), compilato dalla build
come un plugin esterno ma non incluso nel pacchetto. Il plugin integrato e l'API sono nel classpath
del launcher di jpackage (`lib/app`), con le loro licenze; il `.deb` 0.25.0 estratto è stato provato
con l'esempio installato in `data()/plugins`.

## 6. Fasi

| Fase | Contenuto | Verifica |
|---|---|---|
| P1 | Progetto Gradle multi-modulo con `plugin-api` vuoto; nessun cambio di comportamento | Build e test come prima; il pacchetto `.deb` parte |
| P2 | `PluginLoader`, `PluginHost`, descrittori, controllo della versione dell'API e delle classi, `plugins.json`, `--safe-mode`, `TESSILLA_PLUGINS` | Test con JAR di prova: integrato, esterno, duplicato, incompatibile, che lancia eccezioni |
| P3 | Punti di estensione nel core: `CommandRegistry` con migrazione delle scorciatoie, toolbar, pannelli laterali, restorer, pagine delle impostazioni, testi e store per plugin | Test di unità sul registro e sulla migrazione; test UI con un plugin finto |
| P4 | Spostamento del pannello AI in `plugins/assistant`, `AssistantServer` nel core, pulizia di `TessillaApp` | `ClaudePaneTest` e `MarkdownViewTest` passano nel nuovo modulo; prova manuale con plugin attivo e disattivato; layout salvato con un tab Claude |
| P5 | Pagina "Plugin": elenco, attiva/disattiva, installa e rimuovi | Test UI della pagina; installazione di un JAR di esempio |
| P6 | Documentazione per chi scrive plugin (`docs/PLUGIN.md`), plugin di esempio minimo, packaging (il plugin integrato dentro l'app di jpackage), nuova versione minore | Pacchetto `.deb` installato e provato |

## 7. Rischi

- **Scorciatoie salvate.** I nomi dell'enum sono nei file degli utenti: la migrazione di `CLAUDE` va
  provata con un file vecchio.
- **Class loader e JavaFX.** JavaFX è sul module path, l'app sul classpath: i JAR esterni devono
  vedere JavaFX attraverso il class loader dell'app. Da provare presto, in P2.
- **Funzionalità preview.** Tessilla gira su JDK 27 con `--enable-preview`. I plugin vanno compilati
  per Java 27 o precedente e **senza** `--enable-preview`: le classi che usano funzionalità preview
  funzionano solo sulla stessa versione esatta del JDK, e smetterebbero di caricarsi al primo
  aggiornamento del runtime incluso nel pacchetto. Il `PluginLoader` scarta con un messaggio chiaro i
  JAR con classi preview o compilati per un Java più recente, e la documentazione per chi scrive
  plugin lo dice.
- **Fogli di stile.** `getResource` del plugin va risolto con il suo class loader; i CSS del core
  restano dove sono.
- **API troppo larga.** Ogni metodo esposto diventa un impegno. Si parte dal minimo che serve al
  pannello AI e si allarga solo per esigenze reali.
- **Sicurezza.** Nessun isolamento: un plugin può leggere il vault sbloccato. Va detto nella pagina
  dei plugin e nella documentazione.
