# Tessera

Gestore di terminali locali e SSH in JavaFX, con Java 27 e Gradle.

Gestisce terminali locali e SSH in tab e split, che si possono riorganizzare trascinandoli. Accanto a
un terminale SSH si possono gestire i file remoti, caricarli e scaricarli con SFTP o SCP, e inoltrare porte
(locali, remote e SOCKS). Più terminali sullo stesso host possono usare una sola connessione. Pannelli
e tab si possono spostare in altre finestre senza interrompere le sessioni.

Il gestore file mostra i file locali accanto a quelli remoti. Può copiare più file insieme, riprendere i
trasferimenti, modificare testi e permessi sul server, e confrontare e sincronizzare le cartelle. Per ogni host si può scegliere un comando
iniziale per il terminale e, con SCP, la shell che gestisce i file: per esempio `sudo su -`.

Gli host SSH si possono salvare, oppure importare da `~/.ssh/config` e da Tabby. Password e passphrase stanno in un vault cifrato, protetto da una password
principale che non si può recuperare. Preferenze, host e vault si possono esportare in un solo file e
importare su un altro computer. Scorciatoie e prossime tappe sono nel
[piano di sviluppo](docs/PIANO.md).

## Claude e altri assistenti (MCP)

Tessera può fare da server [MCP](https://modelcontextprotocol.io): Claude apre connessioni agli host
salvati, esegue comandi, usa shell interattive e legge, modifica e trasferisce file, con le credenziali
del vault. Chiavi degli host, password e conferme vengono chieste in Tessera.

Il modo più semplice è chattare con Claude dentro Tessera: il pulsante **✦** accanto alle schede (o
`Ctrl+Shift+B`) apre un pannello di chat a destra dei terminali, già collegato a Tessera. Claude mostra
gli strumenti che usa e chiede nel pannello prima di eseguire comandi, con **Consenti**, **Consenti
sempre** o **Rifiuta**; **Interrompi** lo ferma. Con **↑** e **↓** nel campo di testo ritrovi i messaggi
già inviati, anche dopo un riavvio, per mandarli di nuovo con qualche modifica; lo stesso fa **Modifica e
invia di nuovo** nel menu di un tuo messaggio. Può sapere quale scheda stai guardando, e il pulsante
con il terminale apre Claude Code in una scheda, con tutte le sue funzioni. Se il server è spento,
Tessera propone di attivarlo. Serve Claude Code installato (`curl -fsSL https://claude.ai/install.sh |
bash`); se non hai ancora fatto l'accesso, o è scaduto, il pannello lo dice e **Accedi a Claude** apre
una scheda con `claude auth login`: confermato l'accesso nel browser, la scheda si chiude e il messaggio
riparte da solo.

Per usare Tessera da un Claude Code aperto altrove:

1. In Tessera apri **Impostazioni → Claude**, attiva il server e salva.
2. Premi **Copia il comando** ed eseguilo nel terminale. Il comando ha questa forma:

   ```bash
   claude mcp add --transport http --scope user tessera http://127.0.0.1:47821/mcp --header "Authorization: Bearer <token>"
   ```

3. In Claude Code, `/mcp` mostra gli strumenti di Tessera. Tessera deve essere aperto.

Per vedere cosa fa Claude mentre lo fa, premi **Mostra attività** nella stessa scheda: ogni strumento
usato compare con argomenti, durata ed esito, insieme ai client collegati e alle richieste rifiutate.
L'attività viene scritta anche in `~/.local/state/tessera/mcp-activity.log`, leggibile solo da te e
seguibile con `tail -f`. Il contenuto dei file scritti o modificati non viene registrato, solo la lunghezza.

Per i client che supportano solo `stdio`, come Claude Desktop, si può usare un ponte come
`npx mcp-remote http://127.0.0.1:47821/mcp --header "Authorization: Bearer <token>"`. Il token dà accesso a
tutti gli host: tienilo segreto, e generane uno nuovo dalla stessa scheda se serve. Dettagli in M11 nel
[piano](docs/PIANO.md).

## Requisiti

- Linux x86_64
- JDK 27, con `JAVA_HOME` impostata
- Il wrapper `./gradlew` (non serve un Gradle di sistema)
- Xvfb per i test (`sudo apt install xvfb`)

## Comandi

```bash
./gradlew build
```

I test aprono le loro finestre su uno schermo invisibile (Xvfb), quindi non prendono il focus. Per
vederle sul desktop aggiungi `-PtestDisplay=desktop`. Per eseguire solo alcuni test:

```bash
./gradlew test --tests '*SettingsTabsTest'
```

Per avviare Tessera:

```bash
./gradlew run
```

Da VS Code, apri la cartella del progetto e avvia la configurazione **Tessera** con `F5`. Prima di ogni
avvio, Gradle scrive in `build/ide/java.args` le opzioni di Java necessarie.

Per creare un pacchetto `.deb` di prova, in `build/distributions`:

```bash
./gradlew packageDeb
```

Il pacchetto include il JDK 27 usato per la build; per sceglierne un altro aggiungi
`-PruntimeJdk=/percorso/del/jdk`. **Prima di distribuirlo**, leggi i punti ancora aperti in M5 nel
[piano](docs/PIANO.md).

La cartella `tabby/` contiene i sorgenti di Tabby, solo per consultazione: non fa parte della build
ed è esclusa da Git.

## Licenza

Copyright 2026 Andrea Tasca.

Tessera è distribuito con licenza [Apache 2.0](LICENSE); vedi anche [NOTICE](NOTICE). Le librerie
usate mantengono le proprie licenze.
