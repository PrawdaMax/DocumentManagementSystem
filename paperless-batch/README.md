# Paperless Batch

Eigene Spring-Boot-Anwendung (Java 25, Spring Boot 4, JPA, Jackson XML), die jede Nacht die Access-Logs externer
Systeme importiert. Ein externes System (z. B. Intranet, Kundenportal) legt einmal pro Tag eine XML-Datei in den
Eingangsordner: wie oft welches Dokument an diesem Tag aufgerufen wurde. Die Anwendung speichert diese Zahlen in der
Tabelle `document_access` in PostgreSQL.

## Aufbau

| Package       | Klasse                                         | Aufgabe                                                    |
|---------------|------------------------------------------------|------------------------------------------------------------|
| `job`         | `AccessLogJob`                                 | Zeitplan: täglich 01:00 und einmal beim Start              |
| `business`    | `AccessLogImportService`                       | Ablauf: Dateien finden, lesen, speichern, verschieben      |
| `xml`         | `AccessLogParser`, `AccessLog`                 | Datei gegen `access-log.xsd` prüfen und in Records lesen   |
| `persistence` | `DocumentAccessEntity`, `DocumentAccessRepository` | Tabelle `document_access`                              |
| `config`      | `BatchProperties`                              | Ordner und Dateimuster aus der Konfiguration               |

## XML-Format

Formal festgelegt in [`src/main/resources/access-log.xsd`](src/main/resources/access-log.xsd), Beispiele in
[`samples/`](samples).

```xml
<?xml version="1.0" encoding="UTF-8"?>
<accessLog source="intranet" date="2026-12-01">
    <access documentId="1" count="12"/>
    <access documentId="2" count="3"/>
</accessLog>
```

| Element / Attribut   | Pflicht | Regel                                                                  |
|----------------------|---------|------------------------------------------------------------------------|
| `accessLog/@source`  | ja      | Name des externen Systems, 1–100 Zeichen                               |
| `accessLog/@date`    | ja      | Tag der Zugriffe, `YYYY-MM-DD`                                         |
| `access`             | 0..n    | ein Eintrag pro Dokument, jede `documentId` höchstens einmal pro Datei |
| `access/@documentId` | ja      | ganze Zahl > 0                                                         |
| `access/@count`      | ja      | Anzahl der Zugriffe, ganze Zahl > 0                                    |

Externe DTDs und Schemas sind beim Prüfen gesperrt (Schutz vor XXE).

## Ablauf und Fehlerstrategie

Pro Datei im Eingangsordner, die zum Muster passt:

1. gegen das XSD prüfen und lesen,
2. alle Einträge in **einer** Transaktion speichern (`saveAll`): entweder alle oder keiner,
3. die Datei mit Zeitstempel nach `archive/` verschieben.

| Fall                                                        | Ergebnis                                                         |
|-------------------------------------------------------------|------------------------------------------------------------------|
| Datei ungültig (Schema verletzt, kein XML)                   | ERROR im Log, Datei nach `error/`, die anderen laufen weiter      |
| Datei schon importiert (gleiches Dokument, Tag und System)   | Unique-Constraint, ERROR `duplicate key`, Datei nach `error/`     |
| Datenbank nicht erreichbar                                  | Lauf bricht ab, Dateien bleiben im Eingangsordner bis zum nächsten Lauf |
| Datei passt nicht zum Muster                                | bleibt unverändert liegen                                         |

Die Tabelle hat keinen Fremdschlüssel auf `documents`: Die Batch-Anwendung hängt nicht vom Schema des REST-Servers
ab, und externe Systeme dürfen auch Dokumente melden, die inzwischen gelöscht sind.

## Konfiguration

Über Umgebungsvariablen bzw. die `.env` im Hauptordner:

| Variable             | Default (lokal)          | Im Container    | Bedeutung                                   |
|----------------------|--------------------------|-----------------|---------------------------------------------|
| `BATCH_CRON`         | `0 0 1 * * *`            | wie lokal       | Zeitplan (Spring-Cron, 6 Felder, das erste sind Sekunden) |
| `BATCH_TIME_ZONE`    | `Europe/Vienna`          | wie lokal       | Zeitzone des Zeitplans                      |
| `BATCH_FILE_PATTERN` | `access-log-*.xml`       | wie lokal       | Dateinamensmuster (Glob)                    |
| `BATCH_INPUT_DIR`    | `../batch-data/input`    | `/data/input`   | Eingangsordner                              |
| `BATCH_ARCHIVE_DIR`  | `../batch-data/archive`  | `/data/archive` | verarbeitete Dateien                        |
| `BATCH_ERROR_DIR`    | `../batch-data/error`    | `/data/error`   | ungültige oder doppelte Dateien             |

Im Container ist `./batch-data` aus dem Hauptordner nach `/data` gemountet.

## Vorführen

Im Hauptordner, der Stack läuft (`docker compose up -d --build`):

```bash
cp paperless-batch/samples/access-log-*.xml batch-data/input/
docker compose restart batch
docker compose logs batch
ls batch-data/archive batch-data/error
```

Windows (PowerShell): `Copy-Item paperless-batch\samples\access-log-*.xml batch-data\input\`

Erwartet im Log: `Found 3 access log file(s)`, zweimal `Imported … access entries` und ein ERROR
`Could not import access-log-invalid.xml …` (dieser Datei fehlt `date`). Danach liegen die zwei gültigen Dateien mit
Zeitstempel in `batch-data/archive/`, die ungültige in `batch-data/error/`.

Die Daten in PostgreSQL:

```bash
docker compose exec db psql -U paperless -d paperless -c \
  "select document_id, access_date, source_system, access_count, file_name from document_access order by access_date, document_id"
docker compose exec db psql -U paperless -d paperless -c \
  "select document_id, sum(access_count) as total from document_access group by document_id order by total desc"
```

```
 document_id | access_date |  source_system  | access_count |         file_name
-------------+-------------+-----------------+--------------+---------------------------
           1 | 2026-12-01  | intranet        |           12 | access-log-2026-12-01.xml
           2 | 2026-12-01  | intranet        |            3 | access-log-2026-12-01.xml
           3 | 2026-12-01  | intranet        |            7 | access-log-2026-12-01.xml
           1 | 2026-12-02  | customer-portal |            4 | access-log-2026-12-02.xml
           3 | 2026-12-02  | customer-portal |            1 | access-log-2026-12-02.xml

 document_id | total
-------------+-------
           1 |    16
           3 |     8
           2 |     3
```

Dieselbe Datei noch einmal kopieren und `docker compose restart batch`: ERROR `duplicate key`, die Datei landet in
`error/`, die Tabelle bleibt unverändert.

Zeitplan zum Vorführen ändern, z. B. alle 20 Sekunden:
`BATCH_CRON="*/20 * * * * *" docker compose up -d batch`.

## Lokal ohne Docker-Container

Die Datenbank aus dem Stack muss laufen (`docker compose up -d db`), dann in `paperless-batch/`:

```bash
./mvnw spring-boot:run
```

Die Zugangsdaten kommen aus der `.env` im Hauptordner, die Ordner liegen unter `../batch-data/`.

## Tests

```bash
./mvnw verify
```

13 Tests: 7 für den Parser (gültige und ungültige Dateien, XXE-Schutz), 5 für den Import-Service (Datenbank
gemockt, echte Dateien in einem temporären Ordner) und 1 Integrationstest (`AccessLogImportIntegrationTest`), der
mit Testcontainers eine echte PostgreSQL startet und die Beispieldatei importiert. Ohne Docker wird der
Integrationstest übersprungen. Die Testabdeckung misst JaCoCo, der Bericht liegt unter
`target/site/jacoco/index.html`.
