# Document Management System

Semesterprojekt für SWEN3: ein Dokumentenmanagementsystem zum Archivieren von Dokumenten,
mit OCR, KI-generierten Zusammenfassungen und Volltextsuche.

**Stand Sprint 6:** Upload von PDFs über die Web-UI, die Smartphone-App oder die REST-API und Dokumentstatus
mit Verlauf (zusätzlicher Use Case). Die PDFs liegen in RustFS. Nach jedem Upload liest der OCR-Worker den Text
aus dem PDF (Tesseract), der REST-Server speichert ihn, und der Indexing-Worker schreibt ihn nach Elasticsearch.
Danach erzeugt der GenAI-Worker mit Google Gemini eine Zusammenfassung, die der REST-Server in der Datenbank
speichert. Die Web-UI zeigt Text und Zusammenfassung an und sucht über den REST-Server im Volltext.
Ein Integrationstest prüft diesen ganzen Ablauf automatisch gegen den laufenden Stack. Neu ist außerdem die
Batch-Anwendung: Sie liest jede Nacht um 01:00 die Access-Logs externer Systeme (XML) aus einem Eingangsordner und
speichert die Zugriffszahlen pro Dokument in PostgreSQL.

Smartphone-App: siehe [`paperless-mobile/README.md`](paperless-mobile/README.md).
Batch-Anwendung: siehe [`paperless-batch/README.md`](paperless-batch/README.md).

- Repository: https://github.com/PrawdaMax/DocumentManagementSystem
- Kanban-Board: https://github.com/users/PrawdaMax/projects/1

## Architektur

```mermaid
flowchart LR
    phone([Smartphone-App<br/>Expo Go]) -->|HTTP, Port 80 /api| frontend
    browser([Browser]) -->|HTTP, Port 80| frontend["frontend<br/>nginx + Web-UI"]
    frontend -->|/api| rest["rest<br/>REST-Server, Port 8081"]
    rest -->|JPA| db[("db<br/>PostgreSQL")]
    rest -->|PDF speichern| rustfs[("rustfs<br/>Objektspeicher")]
    rest -->|Suche| es[("elasticsearch")]
    rest --> ocrQueue[["ocr-queue"]]
    ocrQueue --> ocr["ocr-worker<br/>Python, Tesseract"]
    ocr -->|PDF laden| rustfs
    ocr --> resultQueue[["ocr-result-queue"]]
    resultQueue --> rest
    rest --> indexQueue[["index-queue"]]
    indexQueue --> indexing["indexing-worker<br/>Python"]
    indexing -->|indexieren| es
    rest --> genaiQueue[["genai-queue"]]
    genaiQueue --> genai["genai-worker<br/>Python"]
    genai -->|HTTPS| gemini[("Google Gemini API")]
    genai --> genaiResultQueue[["genai-result-queue"]]
    genaiResultQueue --> rest
    kibana["kibana"] --> es
    it([Integrationstest<br/>docker compose run]) -->|HTTP /api| frontend
    ext([Externe Systeme]) -->|access-log-*.xml| folder[/"batch-data/input"/]
    folder --> batch["batch<br/>Spring Boot, täglich 01:00"]
    batch -->|Tabelle document_access| db
    batch -->|verarbeitet| archive[/"batch-data/archive"/]
    batch -->|ungültig| error[/"batch-data/error"/]
```

| Ordner                       | Inhalt                                                                         |
|------------------------------|--------------------------------------------------------------------------------|
| `paperless-rest/`            | REST-Server (Java 25, Spring Boot 4, JPA, MapStruct)                           |
| `paperless-frontend/`        | Web-UI (React, Vite, Tailwind), ausgeliefert über nginx                        |
| `paperless-ocr-worker/`      | OCR-Worker (Python 3.14, pika, minio, pdf2image/Poppler, pytesseract)          |
| `paperless-indexing-worker/` | Indexing-Worker (Python 3.14, pika, elasticsearch)                             |
| `paperless-genai-worker/`    | GenAI-Worker (Python 3.14, pika, google-genai)                                 |
| `paperless-mobile/`          | Smartphone-App (React Native, Expo, läuft in Expo Go)                          |
| `paperless-batch/`           | Batch-Anwendung für Access-Logs (Java 25, Spring Boot 4, JPA, Jackson XML)     |
| `batch-data/`                | Ordner der Batch-Anwendung: `input/`, `archive/`, `error/` (Inhalt nicht im Git) |

Die Worker und die Batch-Anwendung teilen keinen Code mit dem REST-Server und auch nicht untereinander.

Der REST-Server hat sechs Schichten, jede ist ein Package: `presentation` (Controller, Listener, Fehlerbehandlung),
`business` (Services, DTOs, Mapper, Validierung, Exceptions), `persistence` (Entities, Repositories),
`messaging` (Nachrichten und Queues von RabbitMQ), `storage` (PDFs in RustFS, über die S3-API)
und `search` (Suche in Elasticsearch).

## Starten

```bash
docker compose up --build
```

Eine `.env` ist nicht nötig: Ohne sie gelten die Default-Zugangsdaten aus `docker-compose.yml`
(Benutzer `paperless`, Passwort `change-me`, nur für die lokale Entwicklung). Eigene Werte mit
`cp .env.example .env` anlegen und anpassen.

| Dienst              | Adresse                                | Login                                                 |
|---------------------|----------------------------------------|-------------------------------------------------------|
| Web-UI              | http://localhost                       | –                                                     |
| REST-API            | http://localhost:8081/api/documents    | –                                                     |
| RabbitMQ-Management | http://localhost:15672                 | `paperless` / `change-me` (oder Werte aus der `.env`) |
| RustFS-Konsole      | http://localhost:9090                  | `paperless` / `change-me` (oder Werte aus der `.env`) |
| Elasticsearch       | http://localhost:9200                  | – (Security ist für die Entwicklung abgeschaltet)     |
| Kibana              | http://localhost:5601                  | –                                                     |

Der REST-Server wartet beim Start auf PostgreSQL, RabbitMQ und RustFS, nicht auf Elasticsearch: Upload und
Anzeige funktionieren also schon, während Elasticsearch noch hochfährt. Elasticsearch braucht etwa 1 GB RAM
und kann eine Minute zum Starten brauchen.

PostgreSQL und RabbitMQ übernehmen die Zugangsdaten nur beim ersten Start. Wurden sie geändert,
die Volumes mit `docker compose down -v` löschen. RustFS liest sie bei jedem Start neu.

### Gemini-API-Key

Für die Zusammenfassungen braucht der GenAI-Worker einen Key für die Gemini-API. Er ist kostenlos in
[Google AI Studio](https://aistudio.google.com/apikey) erhältlich (Free Tier). In die lokale `.env` eintragen:

```
GEMINI_API_KEY=dein-key
GEMINI_MODEL=gemini-3.8-flash
```

Die `.env` steht in `.gitignore`, der Key kommt also nie ins Git. Ohne Key starten trotzdem alle Container:
Der GenAI-Worker loggt `GEMINI_API_KEY is not set`, und jedes Dokument bekommt statt einer Zusammenfassung den
Fehler „Gemini error 400: API key not valid…“. Nach dem Eintragen des Keys reicht `docker compose up -d genai-worker`
und „Retry summary“ bzw. `POST /api/documents/{id}/summary`.

## Sprint 6 prüfen (HOWTO)

### Integrationstest

Voraussetzung ist nur Docker (Docker Desktop mit mindestens 6 GB RAM, besser 8 GB, wegen Elasticsearch). Ein
lokales JDK ist nicht nötig.

```bash
docker compose up -d --build
docker compose run --rm integration-test
```

Der zweite Befehl startet einen JDK-Container im Compose-Netz, baut den REST-Server mit Maven, führt die 101
Unit-Tests und danach den Integrationstest `DocumentWorkflowIT` aus. Erwartet: `Tests run: 1, Failures: 0` für
`DocumentWorkflowIT`, `BUILD SUCCESS` und Exit-Code 0. Der erste Lauf dauert etwa eine Minute (Maven lädt die
Abhängigkeiten in das Volume `maven-cache`), danach nur noch Sekunden.

Der Test spricht von außen über nginx mit der REST-API, also auf demselben Weg wie die Web-UI, und prüft das Epic
„Dokument hochladen und prüfen“ in einem Durchlauf:

1. `HelloWorld.pdf` hochladen → Status `PROCESSING`
2. warten, bis OCR, Indexierung und Zusammenfassung fertig sind → Status `IN_REVIEW`, der OCR-Text enthält
   „Hello World“, `summary` oder `summaryError` ist gefüllt
3. Suche nach „Hello“ findet das Dokument
4. Titel ändern
5. mit Begründung ablehnen → der Verlauf enthält „Document uploaded“, „OCR completed“ und die Begründung
6. löschen → `GET` antwortet mit `404`

Der Test braucht **keinen Gemini-Key**: Ohne Key speichert der Server den Fehler als `summaryError`, das Dokument
geht trotzdem auf `IN_REVIEW`. Mit Key entsteht eine echte Zusammenfassung. Der Test wartet mit Awaitility
höchstens 5 Minuten pro Schritt (ohne Key dauert der ganze Ablauf wenige Sekunden) und löscht sein Dokument am
Ende, er kann also beliebig oft laufen. `docker compose up` startet den Service `integration-test` nicht (Profil `test`).

Alternativ mit lokalem JDK 25 gegen den laufenden Stack (`http://localhost`):

```bash
cd paperless-rest
./mvnw verify -Pintegration-test
./mvnw verify -Pintegration-test -Dit.baseUrl=http://anderer-server
```

Ohne `-Pintegration-test` läuft `./mvnw verify` wie bisher nur mit den Unit-Tests.

Unter Linux legt der Container `paperless-rest/target` als `root` an. Vor einem lokalen Build dann
`sudo rm -rf paperless-rest/target`.

### Batch-Anwendung

Die Batch-Anwendung läuft im Container `batch` (startet mit `docker compose up`). Sie importiert jeden Tag um
01:00 (Wiener Zeit) und zusätzlich einmal beim Start. Zum Vorführen die Beispieldateien in den Eingangsordner
kopieren und den Container neu starten:

```bash
cp paperless-batch/samples/access-log-*.xml batch-data/input/
docker compose restart batch
docker compose logs batch
```

Windows (PowerShell): `Copy-Item paperless-batch\samples\access-log-*.xml batch-data\input\`

Erwartet im Log: `Found 3 access log file(s)`, zweimal `Imported … access entries` und ein ERROR
`Could not import access-log-invalid.xml …` (dieser Datei fehlt `date`). Danach liegen die zwei gültigen Dateien
mit Zeitstempel in `batch-data/archive/`, die ungültige in `batch-data/error/`. Wird dieselbe Datei noch einmal
importiert, lehnt die Datenbank sie ab (`duplicate key`) und sie landet ebenfalls in `error/`.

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

XML-Format (formal festgelegt in `paperless-batch/src/main/resources/access-log.xsd`):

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

Zeitplan und Dateinamensmuster sind über die `.env` konfigurierbar (`BATCH_CRON`, Default `0 0 1 * * *`;
`BATCH_FILE_PATTERN`, Default `access-log-*.xml`). Zum Vorführen z. B. alle 20 Sekunden:
`BATCH_CRON="*/20 * * * * *" docker compose up -d batch` (Spring-Cron hat 6 Felder, das erste sind Sekunden).
Details zu Konfiguration, Ablauf und Fehlerstrategie in [`paperless-batch/README.md`](paperless-batch/README.md).

## Tests und CI

**Teststrategie** (Testpyramide, von unten nach oben):

- **REST-Server:** Unit-Tests pro Schicht (JUnit 5, Mockito, MockMvc), die Mapper werden direkt getestet.
- **Batch-Anwendung:** Unit-Tests für Parser (XSD-Prüfung, XXE-Schutz) und Import-Service (Datenbank gemockt,
  echte Dateien in einem temporären Ordner).
- **Worker:** Unit-Tests mit pytest. RabbitMQ, RustFS, Elasticsearch und Gemini werden gemockt, getestet werden die
  Verarbeitung einer Nachricht, die gesendete Antwort und das Verwerfen fehlerhafter Nachrichten. Die Tests des
  GenAI-Workers brauchen keinen API-Key.
- **Echter OCR-Test** (`paperless-ocr-worker/tests/test_ocr.py`): erzeugt ein PDF mit bekanntem Text und lässt
  Poppler und Tesseract ohne Mocks darüber laufen. Lokal wird er übersprungen, wenn die Programme fehlen,
  in der CI läuft er immer.
- **Web-UI:** hat kaum eigene Logik und wird über Linter und Typprüfung abgesichert.
- **Integrationstest mit echter Datenbank** (`AccessLogImportIntegrationTest`): startet mit Testcontainers
  PostgreSQL und die ganze Batch-Anwendung und importiert die echte Beispieldatei. Ohne Docker wird er übersprungen.
- **End-to-End-Integrationstest** (`DocumentWorkflowIT`): prüft das ganze Epic „Dokument hochladen und prüfen“
  gegen den laufenden Stack, ohne Mocks (siehe [Sprint 6 prüfen](#integrationstest)). Er heißt `*IT` und läuft mit
  Failsafe nur im Maven-Profil `integration-test`, damit der normale Build keinen laufenden Stack braucht.

In den Unit-Tests wird nur an den Systemgrenzen gemockt, sie brauchen also keine laufenden Dienste. Das
Zusammenspiel der Services prüfen die Integrationstests.

**Testabdeckung:** JaCoCo misst die Abdeckung bei `./mvnw verify`, die Berichte liegen unter
`paperless-rest/target/site/jacoco/index.html` bzw. `paperless-batch/target/site/jacoco/index.html`.
Stand Sprint 6: REST-Server 101 Tests, 87 % der Zeilen und 87 % der Branches; Batch-Anwendung 12 Unit-Tests und
1 Integrationstest.

**CI:** GitHub Actions (`.github/workflows/ci.yml`) führt bei jedem Push sieben Jobs aus: REST-Server,
Batch-Anwendung, OCR-Worker (installiert dafür `tesseract-ocr`, `tesseract-ocr-deu` und `poppler-utils`),
Indexing-Worker, GenAI-Worker, Web-UI und den Integrationstest. Der letzte baut den ganzen Stack
(`docker compose up -d --build --wait`), führt `docker compose run --rm integration-test` aus und zeigt bei einem
Fehler die Logs aller Container.

## REST-API

| Methode | Pfad                                   | Beschreibung                             | Antwort            |
|---------|----------------------------------------|------------------------------------------|--------------------|
| GET     | `/api/documents`                       | Alle Dokumente                           | 200                |
| GET     | `/api/documents/search?query={text}`   | Volltextsuche in Titel und OCR-Text, unscharf, beste Treffer zuerst | 200, 400, 503 |
| GET     | `/api/documents/{id}`                  | Ein Dokument                             | 200, 404           |
| GET     | `/api/documents/{id}/file`             | Das PDF, öffnet sich im Browser          | 200, 404, 503      |
| POST    | `/api/documents`                       | PDF hochladen (`file`, optional `title` und `changedBy`) | 201, 400, 413, 503 |
| PUT     | `/api/documents/{id}`                  | Titel, Zusammenfassung und OCR-Text ändern | 200, 400, 404, 409, 503 |
| DELETE  | `/api/documents/{id}`                  | Dokument samt Verlauf, PDF und Suchindex | 204, 404, 409, 503 |
| PATCH   | `/api/documents/{id}/status`           | Status ändern (`status`, optional `comment` und `changedBy`) | 200, 400, 404, 409 |
| GET     | `/api/documents/{id}/history`          | Statusverlauf, neuester Eintrag zuerst   | 200, 404           |
| POST    | `/api/documents/{id}/summary`          | Zusammenfassung neu erzeugen (z. B. nach einem Fehler) | 202, 404, 409, 503 |

Ein Dokument enthält das Feld `content` mit dem OCR-Text. Es ist `null`, solange die OCR noch läuft oder wenn sie
gescheitert ist. Im zweiten Fall steht der Grund in `ocrError`.
Dazu kommen `summary` (die Zusammenfassung) und `summaryError` (der Grund, falls sie fehlgeschlagen ist). Sind
beide `null`, wird die Zusammenfassung noch erzeugt. `POST /{id}/summary` antwortet mit `409`, solange die OCR
nicht fertig ist oder wenn sie gescheitert ist.

`PUT /{id}` braucht immer `title`. `summary` und `content` sind optional: Fehlt ein Feld, bleibt es unverändert.
So kann der Prüfer Fehler von Tesseract oder Gemini korrigieren. Eine eigene Zusammenfassung löscht
`summaryError`, und ein geänderter Text wird neu indexiert, damit die Suche ihn findet.

### Prüf-Workflow (zusätzlicher Use Case)

Jedes Dokument durchläuft einen Prüfablauf: Das System liest den Text und fasst ihn zusammen, danach prüft ein
Mensch das Dokument und gibt es frei oder lehnt es ab. Freigegebene Dokumente werden archiviert und sind dann
schreibgeschützt. Der Verlauf zeigt jeden Schritt mit Zeitpunkt, Kommentar und Namen.

- **Automatisch bis zur Prüfung:** Nach dem Upload steht ein Dokument auf `PROCESSING` (Uhr-Symbol), solange OCR
  und Zusammenfassung laufen. Ist die Zusammenfassung fertig oder fehlgeschlagen, wurde kein Text gefunden oder ist
  die OCR gescheitert, setzt der Server es auf `IN_REVIEW`. Während der Verarbeitung ist nur `REJECTED` möglich, z. B. wenn ein Auftrag
  hängen bleibt.
- **Ablehnen nur mit Begründung:** `REJECTED` braucht einen Kommentar, sonst antwortet der Server mit `409`.
- **Gesperrt während der Verarbeitung und im Archiv:** Bei `PROCESSING` und `ARCHIVED` lehnt der Server Änderungen
  und eine neue Zusammenfassung mit `409` ab. Während der Verarbeitung würde sonst das Ergebnis von OCR oder Gemini
  die Korrektur des Prüfers überschreiben.
- **Löschen nur bei `RECEIVED` oder `REJECTED`**, sonst `409`. Ein geprüftes Dokument muss erst abgelehnt werden.
- **Name im Verlauf:** Es gibt keine Benutzerverwaltung. Web-UI und App fragen einmal nach dem Namen und speichern
  ihn lokal (Browser: `localStorage`, App: AsyncStorage auf dem Gerät, bleibt nach Neustart und Updates erhalten).
  Beim Upload und bei jedem Statuswechsel schicken sie ihn als `changedBy` mit. Einträge der Verarbeitung (OCR,
  Zusammenfassung) haben keinen Namen.

Nicht erlaubte Wechsel lehnt der Server mit `409` ab:

| Status                       | Erlaubte Wechsel        |
|------------------------------|-------------------------|
| `RECEIVED` (Eingang)         | `IN_REVIEW`, `REJECTED` |
| `PROCESSING` (automatisch)   | `REJECTED`              |
| `IN_REVIEW`                  | `DONE`, `REJECTED`      |
| `REJECTED`                   | `IN_REVIEW`             |
| `DONE`                       | `ARCHIVED`              |
| `ARCHIVED`                   | – (Endzustand)          |

## Nachrichten (RabbitMQ)

REST-Server und Worker teilen keinen Code. Der Vertrag zwischen ihnen sind diese JSON-Nachrichten in durable
Queues. Die PDFs liegen in RustFS im Bucket `documents`.

| Queue              | Von → An                 | Nachricht                                                                                     |
|--------------------|--------------------------|-----------------------------------------------------------------------------------------------|
| `ocr-queue`        | REST → OCR-Worker        | `{"documentId": 1, "fileName": "rechnung.pdf", "objectKey": "3f2c9a1e-….pdf"}`                 |
| `ocr-result-queue` | OCR-Worker → REST        | `{"documentId": 1, "content": "Erkannter Text ...", "error": null}` bzw. `{"documentId": 1, "content": null, "error": "PDFPageCountError: Unable to get page count"}` |
| `index-queue`      | REST → Indexing-Worker   | `{"documentId": 1, "title": "Rechnung", "content": "Erkannter Text ..."}`                     |
| `genai-queue`      | REST → GenAI-Worker      | `{"documentId": 1, "content": "Erkannter Text ..."}`                                          |
| `genai-result-queue` | GenAI-Worker → REST    | `{"documentId": 1, "summary": "Kurze Zusammenfassung ...", "error": null}` bzw. `{"documentId": 1, "summary": null, "error": "Gemini error 429: Quota exceeded"}` |

Ablauf beim Upload:

1. Der REST-Server prüft die Datei (Endung `.pdf` und Magic Bytes `%PDF-`) und legt das PDF unter
   `<UUID>.pdf` in RustFS ab. Ist RustFS nicht erreichbar, entsteht nichts, und der Client bekommt `503`.
2. Danach speichert er das Dokument mit Status `RECEIVED` und gleich danach `PROCESSING` und schickt in derselben
   Transaktion den Auftrag in die
   `ocr-queue`. Ist RabbitMQ nicht erreichbar, wird das Speichern zurückgerollt, das PDF wieder gelöscht, und der
   Client bekommt `503`.
3. Der OCR-Worker lädt das PDF aus RustFS, wandelt jede Seite mit Poppler in ein Bild (300 dpi) und liest den
   Text mit Tesseract (Deutsch und Englisch). Das Ergebnis schickt er **immer** in die `ocr-result-queue`: den Text
   oder den Fehler (z. B. kaputtes oder verschlüsseltes PDF, PDF nicht in RustFS). Kurze Ausfälle von RustFS
   überbrückt der MinIO-Client selbst (bis zu 5 Versuche mit Backoff).
4. Der REST-Server speichert den Text im Feld `content`, schreibt „OCR completed“ in den Verlauf und schickt das
   Dokument in die `index-queue`. Nach einer Änderung von Titel oder Text schickt er es erneut. Bei einem Fehler
   speichert er ihn in `ocrError`, schreibt „OCR failed“ in den Verlauf und setzt den Status auf `IN_REVIEW`. Dann wird
   nichts indexiert und nichts zusammengefasst, der Prüfer sieht den Grund und kann das Dokument ablehnen und löschen.
5. Der Indexing-Worker schreibt es in den Elasticsearch-Index `documents`, die Dokument-ID ist auch die
   Elasticsearch-ID. Ist Elasticsearch nicht erreichbar (Verbindungsfehler, Timeout), versucht er es nach 2, 4, 8
   und 16 Sekunden erneut, also gut 30 Sekunden lang.
6. Die Suche der Web-UI fragt den REST-Server. Er holt die passenden IDs aus Elasticsearch und die Dokumente
   aus PostgreSQL.
7. Zusammen mit Schritt 4 schickt der REST-Server den Text in die `genai-queue`. Ist der Text leer, schickt er
   nichts, speichert sofort den Fehler „No text was found, so there is nothing to summarize“ und setzt den Status
   auf `IN_REVIEW`.
8. Der GenAI-Worker schickt höchstens 50 000 Zeichen an Gemini (bis zu 3 Versuche bei 408, 429, 5xx und
   Netzwerkfehlern) und schickt **immer** ein Ergebnis in die `genai-result-queue`: die Zusammenfassung oder den Fehler.
9. Der REST-Server speichert `summary` bzw. `summaryError`, setzt den Status von `PROCESSING` auf `IN_REVIEW` und
   schreibt „Summary generated“ bzw. „Summary failed“ in den Verlauf.

Die Worker bestätigen eine verarbeitete Nachricht mit `ack`. Ist die Nachricht selbst kaputt (ungültiges JSON,
fehlendes Feld), loggen sie den Fehler als ERROR und verwerfen sie (`nack` ohne Requeue). Fehler bei OCR und
Gemini verwerfen OCR- und GenAI-Worker nicht, sondern schicken sie als Ergebnis zurück (siehe
Design-Entscheidungen). Der Indexing-Worker verwirft eine Nachricht erst, wenn Elasticsearch auch nach allen
Wiederholungen nicht erreichbar ist oder einen anderen Fehler meldet. Verlieren die Worker die Verbindung zu RabbitMQ, startet Docker sie neu.

## Validierung, Fehlerbehandlung und Logging

Eingaben werden mehrfach geprüft: im Formular der Web-UI, im Controller (Bean Validation) und im Service
(PDF-Prüfung, Länge von Titel, Dateiname, Name und Suchanfrage, erlaubte Statuswechsel, Regeln des Prüf-Workflows). Jede Schicht hat eigene Exceptions, nur der `GlobalExceptionHandler`
übersetzt sie in HTTP-Antworten:

| Schicht      | Exception                                                                               | Antwort       |
|--------------|-----------------------------------------------------------------------------------------|---------------|
| Persistence  | `DataAccessException` (von Spring)                                                      | 500           |
| Business     | `ResourceNotFoundException`, `InvalidDocumentException`, `InvalidSearchQueryException`, `InvalidStatusChangeException`, `DocumentNotReadyException`, `DocumentLockedException` | 404, 400, 400, 409, 409, 409 |
| Messaging    | `MessagePublishException` (RabbitMQ nicht erreichbar)                                   | 503           |
| Storage      | `StorageException` (RustFS nicht erreichbar)                                            | 503           |
| Search       | `SearchException` (Elasticsearch nicht erreichbar)                                      | 503           |
| Presentation | Fallback für alles Unerwartete                                                          | 500           |

Geloggt wird auf `INFO` für Abläufe (Upload, Statuswechsel, gesendete und empfangene Nachrichten), auf `WARN`
für Client-Fehler wie 400, 404 und 409 und auf `ERROR` mit Stacktrace für Server-Fehler.
Die Logs zeigt `docker compose logs rest`, `docker compose logs ocr-worker`, `docker compose logs indexing-worker`
bzw. `docker compose logs genai-worker`. Ein fehlgeschlagener Gemini-Aufruf erscheint im GenAI-Worker als ERROR mit
Stacktrace und im REST-Server als WARN.

## Design-Entscheidungen

- **Interfaces an den Systemgrenzen** (`DocumentRepository`, `MessagePublisher`, `FileStorage`, `SearchIndex`):
  Der Service kennt nur die Interfaces und lässt sich mit Mocks testen. Die Worker bekommen den Speicher- bzw. Elasticsearch-Client
  im Konstruktor übergeben, damit die Tests ihn ersetzen können.
- **MapStruct statt handgeschriebener Mapper:** Die Mapper sind nur noch Interfaces, MapStruct erzeugt den Code
  beim Kompilieren. Vergessene Felder fallen dadurch als Warnung im Build auf.
- **Listener in `presentation`:** Controller, `OcrResultListener` und `GenAiResultListener` sind Eingänge von außen und rufen nur
  den Service auf. Läge der Listener in `messaging`, gäbe es einen Paketzyklus `business` ↔ `messaging`.
- **`MultipartFile` bleibt im Controller:** Die Business-Schicht bekommt ein `DocumentUploadDto` und bleibt
  unabhängig von HTTP.
- **Senden in der Transaktion:** Es gibt kein gespeichertes Dokument ohne OCR-Auftrag.
- **RustFS statt MinIO:** Die Aufgabe nennt MinIO, das offizielle Image `minio/minio` gibt es auf Docker Hub aber
  nicht mehr, und das GitHub-Repo von MinIO ist archiviert. Der Lektor hat RustFS vorgeschlagen. Es hat dieselbe
  S3-API und läuft wie in der Vorgabe auf Port 9000 (API) und 9090 (Web-Konsole). Der Code spricht nur S3 über das
  MinIO-SDK, ein anderer S3-Speicher ändert also nur `docker-compose.yml`.
- **Poppler statt Ghostscript:** Tesseract liest nur Bilder, keine PDFs. Die Aufgabe nennt dafür Ghostscript
  „or the like“. Wir nehmen Poppler (`pdftoppm`), das genauso jede PDF-Seite in ein Bild umwandelt. Die
  Python-Bibliothek `pdf2image` braucht dafür nur einen Aufruf (`convert_from_bytes`), danach liest Tesseract
  den Text auf Deutsch und Englisch.
- **ELK ohne Logstash:** Elasticsearch speichert und durchsucht die Texte, Kibana (http://localhost:5601) ist die
  Web-Oberfläche dazu, z. B. für `GET documents/_search?q=Hello` in den Dev Tools. Logstash ist eine Pipeline,
  die Daten (meist Logs) einsammelt, umformt und an Elasticsearch weitergibt. Keine Aufgabe braucht das, der
  Indexing-Worker schreibt direkt in Elasticsearch. Logstash würde etwa 1 GB RAM und eine eigene
  Pipeline-Konfiguration kosten, ohne etwas beizutragen.
- **PDFs in RustFS, nicht in der Nachricht:** Die Nachricht enthält nur den `objectKey`, so bleiben die
  Nachrichten klein, und auch große PDFs passen durch RabbitMQ. RustFS ist S3-kompatibel, deshalb reicht im
  REST-Server und im Worker der MinIO-Client. Schlägt nach dem Speichern des PDFs etwas fehl, löscht der
  REST-Server es wieder (Kompensation).
- **Worker in Python:** Die Worker sollen unabhängig voneinander laufen. Python hat gute Bibliotheken für
  Tesseract, Elasticsearch und Gemini.
- **Der REST-Server verteilt die Aufträge:** Die Worker kennen nur ihre Queues, nicht einander. Fällt einer aus,
  warten seine Aufträge in der Queue. Der REST-Server bleibt die einzige Stelle, die in die Datenbank schreibt.
- **Eigener Indexing-Worker:** Das Indexieren ist vom OCR getrennt. So kann man den Index neu aufbauen oder
  Elasticsearch austauschen, ohne die OCR anzufassen.
- **Dokument-ID als Elasticsearch-ID:** Wird ein Dokument erneut indexiert, überschreibt es den alten Eintrag,
  statt einen zweiten anzulegen.
- **Suche über den REST-Server:** Die Web-UI spricht nie direkt mit Elasticsearch. Elasticsearch bleibt intern,
  und die Suche ist Teil der REST-API, als eigener `DocumentSearchService` neben dem `DocumentService`.
  Elasticsearch liefert nur die IDs in der Reihenfolge der Relevanz, die Daten kommen aus PostgreSQL. Gelöschte
  Dokumente fallen so heraus, auch wenn sie noch im Index stehen.
- **Gemini- und OCR-Fehler als Ergebnis statt `nack`:** Ein falscher Key, ein erschöpftes Kontingent oder ein
  Ausfall von Gemini ist kein Fehler der Nachricht, ein kaputtes PDF auch nicht. Der REST-Server wartet auf beide
  Ergebnisse. Würde der Worker die Nachricht verwerfen, bliebe das Dokument für immer auf `PROCESSING`. So sieht der
  Benutzer den Grund und kann die Zusammenfassung mit `POST /{id}/summary` neu anstoßen bzw. das Dokument ablehnen.
  Nur kaputte Nachrichten (kein JSON, Feld fehlt) werden verworfen.
- **Retry beim Indexieren:** Auf das Indexieren wartet niemand. Scheitert es, fällt das nur dadurch auf, dass die
  Suche das Dokument nicht findet. Deshalb wiederholt der Indexing-Worker es bei Verbindungsfehlern und Timeouts
  selbst (Backoff 2, 4, 8, 16 s), statt die Nachricht sofort zu verwerfen. Den RabbitMQ-Heartbeat haben wir dafür wie
  bei den anderen Workern auf 10 Minuten gestellt.
- **Retry im SDK:** Das offizielle SDK `google-genai` wiederholt Anfragen bei 408, 429, 5xx und Netzwerkfehlern
  selbst (3 Versuche mit exponentiellem Backoff, 60 s Timeout pro Versuch). Eigener Retry-Code ist nicht nötig.
- **Modell konfigurierbar:** Das Modell steht in `GEMINI_MODEL` (Default `gemini-3.8-flash`). Wird es abgekündigt,
  reicht eine Änderung in der `.env`, der Code bleibt gleich.
- **Automatisch aktualisieren durch Nachfragen:** Web-UI und App laden Liste und Detailseite alle 10 Sekunden neu
  (während der Verarbeitung öfter) und sofort, wenn der Tab bzw. die App wieder in den Vordergrund kommt. So sieht
  man auch Änderungen aus einem anderen Browser oder vom Handy. Push vom Server (z. B. Server-Sent Events) wäre
  sofort, braucht aber mehr Code im REST-Server, in nginx und in beiden Clients.
- **Integrationstest im Compose-Profil:** Der Test läuft in einem JDK-Container im Compose-Netz und spricht über
  nginx mit dem Server, genau wie die Web-UI. Der Lektor und die CI brauchen dafür nur Docker und denselben Befehl.
  Er wartet mit Awaitility auf jeden Zustand statt mit `Thread.sleep`: so schnell wie das System und trotzdem
  robust, wenn der Stack noch startet. Er nutzt die DTOs des REST-Servers und braucht keine neuen Abhängigkeiten.
- **Batch als eigene Anwendung:** Die Aufgabe verlangt eine zusätzliche Anwendung. Sie hat einen eigenen
  Lebenszyklus (läuft nachts), eigene Abhängigkeiten und eine eigene Tabelle `document_access` ohne Fremdschlüssel
  auf `documents`. Ein Fehler im Batch stört die REST-API nicht, und externe Systeme dürfen auch Dokumente melden,
  die inzwischen gelöscht sind. Technik wie im REST-Server (Spring Boot, JPA), damit das Team sie schon kennt.
- **XSD und Jackson XML:** Das Schema legt das Format formal fest und prüft jede Datei (auch doppelte
  Dokument-IDs), Jackson macht aus dem geprüften XML Java-Records. Externe DTDs und Schemas sind abgeschaltet
  (Schutz vor XXE).

## Stabilität

| Muster                                            | Wo                                                                                                    |
|---------------------------------------------------|-------------------------------------------------------------------------------------------------------|
| Schichtspezifische Exceptions, zentral übersetzt  | `StorageException`, `SearchException`, `MessagePublishException`, Business-Exceptions → `GlobalExceptionHandler` |
| Timeouts statt Hängen                             | RabbitMQ 5 s, Elasticsearch 5 s, RustFS 5 s (`StorageConfig`) → schnelles `503`                       |
| Retry mit Backoff                                 | Gemini-SDK (3 Versuche bei 408/429/5xx); MinIO-Client im OCR-Worker; Indexing-Worker (2/4/8/16 s); Batch: Datei bleibt bei DB-Ausfall liegen → nächster Lauf |
| Kompensation                                      | Upload: PDF wird wieder gelöscht, wenn DB oder RabbitMQ scheitern                                     |
| Fehler als Ergebnis statt Verwerfen               | OCR- und GenAI-Worker schicken `error`, Dokument geht trotzdem auf `IN_REVIEW`, „Retry summary“        |
| Poison Messages verwerfen                         | Worker: `nack` ohne Requeue; REST: `default-requeue-rejected=false`                                   |
| Quarantäne                                        | Batch: ungültige oder doppelte Dateien nach `batch-data/error/`                                       |
| Idempotenz                                        | Elasticsearch-ID = Dokument-ID; Batch: Unique-Constraint (Dokument, Tag, System)                      |
| Selbstheilung                                     | `restart: unless-stopped`, Healthchecks, `depends_on: condition`, Worker verbinden sich neu           |

## Bekannte Grenzen

- **Längere Ausfälle:** Ist RustFS länger nicht erreichbar, meldet der OCR-Worker das als Fehler, und das Dokument
  geht ohne Text auf `IN_REVIEW`. Eine erneute OCR gibt es nicht, das PDF muss neu hochgeladen werden. Ist
  Elasticsearch länger als etwa 30 Sekunden weg, verwirft der Indexing-Worker die Nachricht, und das Dokument fehlt
  in der Suche, ohne dass die UI das anzeigt. Eine Änderung von Titel oder Text indexiert es erneut.
  Eine Dead-Letter-Queue haben wir bewusst nicht eingebaut: Die Queues werden vom REST-Server und von den Workern
  deklariert, neue Queue-Argumente müssten überall gleich sein, und RabbitMQ lehnt geänderte Argumente bestehender Queues ab (`PRECONDITION_FAILED`). Jeder
  müsste also seine RabbitMQ-Daten löschen, für einen Fall, der im Normalbetrieb nicht auftritt.
- **Lange OCR blockiert den Worker:** Der OCR-Worker bearbeitet einen Auftrag nach dem anderen (`prefetch_count=1`).
  Der RabbitMQ-Heartbeat ist auf 10 Minuten gestellt, damit große PDFs die Verbindung nicht abreißen lassen.
- **OCR-Qualität:** Tesseract liest gedruckten Text in Deutsch und Englisch gut, Handschrift, schiefe Scans und
  Tabellen schlecht. Eingebetteter Text in digitalen PDFs wird nicht direkt übernommen, sondern auch per OCR gelesen.
- **Keine Sicherheit in der Entwicklungsumgebung:** Elasticsearch und Kibana laufen ohne Login, die Zugangsdaten
  stehen als Defaults im Klartext in `docker-compose.yml` (bzw. in der `.env`).
- **Suche erst nach dem Indexieren:** Ein frisch hochgeladenes Dokument wird erst gefunden, wenn OCR und
  Indexierung fertig sind.
- **Free Tier von Gemini:** Das kostenlose Kontingent ist begrenzt (aktuelle Werte unter
  https://aistudio.google.com/rate-limit). Bei vielen Uploads oder hoher Last bei Google antwortet Gemini mit 429
  bzw. 503. Nach den 3 Versuchen bekommt das Dokument dann einen `summaryError` und kann neu angestoßen werden.
- **Datenschutz:** Im Free Tier darf Google die gesendeten Texte zur Verbesserung seiner Modelle nutzen. Keine
  vertraulichen PDFs hochladen.
- **Lange Texte werden gekürzt:** An Gemini gehen höchstens die ersten 50 000 Zeichen eines Dokuments.

## Zeiterfassung

Ungefährer Aufwand pro Person und Sprint in Stunden.

| Sprint    | Andrij                                                                                   |   Std. | Maximilian                                                                                       |   Std. |
|-----------|------------------------------------------------------------------------------------------|-------:|--------------------------------------------------------------------------------------------------|-------:|
| 1         | Projekt-Setup, Datenbank und Docker, REST-API mit Unit-Tests, Dokumentstatus mit Verlauf |     10 | GitHub-Repository, Kanban-Board und Issues                                                       |      3 |
| 2         | Zugangsdaten in `.env`, Web-UI in Komponenten, Detailseite und Validierung               |      5 | Web-UI mit nginx und Docker                                                                      |      7 |
| 3         | RabbitMQ in Compose, OCR-Worker, Fixes nach dem Merge, CI, README                        |      9 | Upload in REST-Server und Web-UI, Nachrichten an RabbitMQ, Exceptions pro Schicht, Logging       |     10 |
| 4         | PDFs in RustFS, OCR-Ergebnis speichern, Volltextsuche, PDF-Ansicht, README               |     17 | OCR- und Indexing-Worker, RustFS, Elasticsearch und Kibana, MapStruct, Web-UI für Text und Suche |     15 |
| 5         | Smartphone-App, Prüf-Workflow (Status `PROCESSING`, Namen, automatisches Neuladen)       |     12 | GenAI-Worker, Zusammenfassung im REST-Server und in der Web-UI                                   |     13 |
| 6         | Batch-Anwendung, Zusammenfassung und OCR-Text bearbeiten                                 |     13 | Integrationstest mit CI-Job, README für Sprint 6, Fix für gescheiterte OCR                       |     15 |
| **Summe** |                                                                                          | **66** |                                                                                                  | **63** |

## Lessons Learned

- Schnittstellen vorher gemeinsam festlegen: Durch den festgelegten Nachrichtenvertrag ließen sich GenAI-Worker
  und REST-Server einzeln testen, mit Testnachrichten über die RabbitMQ-Oberfläche.
- Merges prüfen: Ein Konflikt hat alte README-Abschnitte zurückgebracht
- Pull Requests und CI früh nutzen, statt lokal zu mergen.
- Externe APIs können jederzeit ausfallen: Gemini hat beim Testen mehrfach mit 503 („high demand“) geantwortet.
  Fehler zu speichern und neu anstoßen zu können war wichtiger als der Erfolgsfall.
- Integrationstests früher schreiben: Der Test prüft in Sekunden, was wir vorher in jedem Sprint von Hand
  durchgeklickt haben.
- Asynchrone Abläufe abwarten statt schlafen: Mit Awaitility ist der Test schnell und trotzdem stabil, ein festes
  `sleep` wäre entweder zu kurz oder unnötig lang.
- Gemeinsame Dateien an verschiedenen Stellen ändern: Weil jeder seine Teile von `docker-compose.yml` und `ci.yml`
  an einer anderen Stelle eingefügt hat, gab es beim Merge keine Konflikte.
