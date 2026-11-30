# Tessera

Gestore di terminali locali e SSH in JavaFX, con Java 27 e Gradle.

Gestisce terminali locali e SSH in tab e split, che si possono riorganizzare trascinandoli. Gli host
SSH si possono salvare. Password e passphrase stanno in un vault cifrato, protetto da una password
principale che non si può recuperare. Scorciatoie e prossime tappe sono nel
[piano di sviluppo](docs/PIANO.md).

## Requisiti

- Linux x86_64
- JDK 27, con `JAVA_HOME` impostata
- Il wrapper `./gradlew` (non serve un Gradle di sistema)

## Comandi

```bash
./gradlew build
```

```bash
./gradlew run
```

La cartella `tabby/` contiene i sorgenti di Tabby, solo per consultazione: non fa parte della build
ed è esclusa da Git.

## Licenza

Copyright 2026 Andrea Tasca.

Tessera è distribuito con licenza [Apache 2.0](LICENSE); vedi anche [NOTICE](NOTICE). Le librerie
usate mantengono le proprie licenze.
