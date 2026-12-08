# Athlete – Spezifikation v0.3 (Entwurf zur gemeinsamen Verfeinerung)

Stand: 2026-12-08 · Status: Entwurf. Beschlossen sind bisher: Name „Athlete“, App-ID `malteish.athlete` (Nightly: `malteish.athlete.nightly`), Repository-Name `athlete`, MIT-Lizenz, Kraft vor Planung, Karte über OsmAnd, Code und Entwicklerdoku auf Englisch, Vorrang für Training und Trainingspläne vor Erholungs- und HRV-Auswertung.
Grundlage sind sieben Rechercheberichte in [`docs/research/`](research/). Angaben, die dort als unbelegt markiert sind, stehen in [Abschnitt 13](#13-risiken-und-ungeprüfte-annahmen).

Kennzeichnung im Text: **[MVP]** erste nutzbare Version · **[Später]** geplant, aber nicht zuerst · **[Nicht]** bewusst ausgeschlossen.

---

## 1. Vision und Leitprinzipien

Ein Trainingsbegleiter für Android, der Kraft, Ausdauer und Erholung in *einer* App zusammenführt und beim **Ausführen, Lernen und Planen** hilft. Gebaut für Menschen, die mehrere Disziplinen kombinieren, auf ein fernes Ziel hinarbeiten und ihre Daten selbst besitzen wollen.

1. **Lokal.** Keine Cloud, kein Konto; alle Daten liegen auf dem Gerät. Die App braucht derzeit kein Internet und fordert die Berechtigung deshalb nicht an. Das ist kein Dogma: Sobald eine Funktion davon wirklich profitiert, wird neu entschieden.
2. **Rohdaten sind heilig.** RR-Intervalle, GPS-Punkte und Sätze werden unverändert gespeichert. Jede Auswertung ist daraus neu berechenbar und trägt eine Algorithmus-Version.
3. **Ehrliche Zahlen.** Schätzwerte werden als Schätzung mit Fehlerbereich gezeigt, Bewertungen gegen den persönlichen Normalbereich statt gegen Bevölkerungsnormen. Kein undurchsichtiger Gesamt-Score.
4. **Werkzeug, kein Coach.** Die App macht Pläne anlegbar, anpassbar und überprüfbar. Planinhalte und ihre Bewertung entstehen außerhalb; die App gibt keine medizinischen Ratschläge.
5. **Daten gehören dem Nutzer.** Vollständiger, dokumentierter Export und Import von Daten *und* Einstellungen, sichtbar platziert.
6. **Modernes UI als Kernanforderung.** Schnell, einhändig bedienbar, ohne Streak-Druck, Social Feed oder Gamification.
7. **Zusammenstecken statt nachbauen.** Was ein anderes Werkzeug gut erledigt, bleibt dort und wird über offene Dateiformate und Android-Intents angebunden: Karten in OsmAnd, Planerstellung mit KI-Assistent oder Texteditor, Ordner-Synchronisation mit Syncthing. Die App selbst bleibt *eine* App, weil ihr Wert im gemeinsamen Datenbestand liegt (siehe [Abschnitt 8](#8-technik)).

## 2. Zielgruppe und Referenz-Anwendungsfall

Technisch versierte Freizeitsportler mit Brustgurt. Als Leitbeispiel für die Auslegung dient: kraftsporterfahrene Person, Wiedereinstieg ins Laufen nach einer Verletzung, Fernziel ein langer Hindernislauf in rund zehn Monaten. Daraus folgen die Schwerpunkte dieser Spezifikation:

- Training nach **Phasen** und **Fähigkeiten** statt nach Sportarten
- **Langzeitziele** mit Zwischenmeilensteinen und Ausweichzielen
- **Belastungssteuerung und Verletzungsprävention** über nachvollziehbare Warnregeln
- **Geh-Lauf-Intervalle**, Indoor-Einheiten ohne GPS (Laufband) und Alternativtraining
- **VO2max-Verlauf** mit phasengerechten Methoden

**Priorität:** Zuerst kommt, was zweifelsfrei funktioniert und täglich gebraucht wird: Training aufzeichnen und nach Plan trainieren. Erholungs- und HRV-Auswertung beruht auf einer schwächeren Datenlage und ist Zugabe für später. Die RR-Intervalle werden trotzdem von Anfang an mitgespeichert, weil das nichts kostet und spätere Auswertungen rückwirkend ermöglicht.

Zielsystem: Pixel 8 Pro mit GrapheneOS (derzeit Android 17), Polar H10. Andere Geräte und Gurte sollen funktionieren, werden aber nicht aktiv getestet.

## 3. Funktionsumfang

### 3.1 Aufzeichnung Ausdauer

- **[MVP]** Sportarten Laufen, Gehen/Wandern, Radfahren, freies Cardio; jeweils outdoor (GPS) oder indoor (ohne GPS, Distanz manuell nachtragbar).
- **[MVP]** Erfasst werden Herzfrequenz, RR-Intervalle, GPS-Rohpunkte, barometrische Höhe, Runden, Pausen, Sensorlücken.
- **[MVP]** Strukturierte Einheiten als Schrittfolge (Dauer oder Distanz, Ziel als HF-Zone, Tempo oder Belastungsempfinden, Wiederholungen), mit Sprachansage und Vibrationsmuster. Damit sind Geh-Lauf-Intervalle abgedeckt.
- **[MVP]** Aufzeichnung läuft stundenlang bei ausgeschaltetem Bildschirm und übersteht einen Absturz der App (fortlaufendes Schreiben in die Datenbank, höchstens 5 s Verlust).
- **[MVP]** Nach jeder Einheit: Belastungsempfinden (Session-RPE, 0–10) und optional Schmerz-Check-in.
- **[MVP]** Auswertung je Einheit: Zeit in Zonen, Tempo, Höhenmeter, HF-Drift, Effizienzfaktor (Tempo je Herzschlag), Erholungspuls nach 60 s, Trainingslast.
- **[MVP]** „In OsmAnd anzeigen“: Die Strecke wird als GPX an OsmAnd übergeben. Eine eigene Karte baut die App nicht; ohne OsmAnd zeigt sie die Streckenlinie ohne Hintergrund.
- **[Später]** Live-Kopplung mit OsmAnd während der Einheit (Strecke dort mitlaufen lassen, Navigation entlang einer geplanten Route), steigungsbereinigtes Tempo, weitere Sensoren (Trittfrequenz, Leistung).

### 3.2 Kraftsport

- **[MVP]** Satzweises Protokoll: Übung, Last, Wiederholungen, Satztyp (Aufwärm-, Arbeits-, Drop-, AMRAP-Satz), optional „Wiederholungen in Reserve“ (RIR). Supersätze als Gruppierung. Pausenzeit ergibt sich aus den Zeitstempeln.
- **[MVP]** Jede Übung hat ein Messprofil, das die Eingabefelder bestimmt: Gewicht×Wdh., Körpergewicht (mit Zusatzlast oder Unterstützung), nur Wdh., Zeit (Halteübungen), Gewicht×Zeit, Distanz×Gewicht (Tragen), Distanz×Zeit, Geräteeinheiten. Das deckt Calisthenics, Griff- und Trageübungen ab.
- **[MVP]** Übungskatalog aus dem wger-Datenbestand (Texte, deutsch und englisch, Lizenz CC BY-SA) plus eigene Übungen und Varianten.
- **[MVP]** Vorlagen, „letztes Mal“-Werte, vorgeschlagene nächste Last nach wählbarer Regel (linear, doppelte Progression, RIR-Ziel). Jeder Vorschlag zeigt seine Begründung.
- **[MVP]** Kennzahlen: geschätztes 1RM (Epley, mit Fehlerband, nur bis 12 Wdh.), harte Sätze je Muskelgruppe und Woche, Bestleistungen (Gewicht, Wdh. bei Gewicht, Zeit, Distanz).
- **[MVP]** Herzfrequenz läuft mit, wenn der Gurt verbunden ist; sie wird beschreibend gezeigt.
- **[Später]** Wellen-/Blockprogramme, Entlastungswochen-Logik, Hantelscheiben-Rechner.
- **[Nicht]** Kalorienschätzung aus Herzfrequenz im Krafttraining, „Kraftstandards“-Tabellen.

### 3.3 Erholung (Zugabe, nach den Kernfunktionen)

Dieser Bereich ist bewusst nachrangig. Im MVP bleibt davon nur, was Training und Planung direkt brauchen.

- **[MVP]** Körpergewicht mit geglättetem Trend (wird für Übungen mit Körpergewicht gebraucht).
- **[MVP]** Freie Tagesnotiz und Marker (krank, Reise, Pause), weil sie Plan und Ziele anhalten.
- **[Später]** Geführte **Morgenmessung**: 3 min, davon die ersten 60 s zur Stabilisierung, freie Atmung, feste Körperposition. Ergebnis RMSSD und Ruhepuls, Signalqualität live sichtbar.
- **[Später]** Artefakterkennung nach Lipponen & Tarvainen (das Verfahren hinter Kubios). Messungen mit über 5 % korrigierten Schlägen gehen nicht in die Basislinie ein.
- **[Später]** Bewertung: 7-Tage-Mittel von ln(RMSSD) gegen den persönlichen 60-Tage-Normalbereich; ebenso Ruhepuls. Darstellung als Ampel *je Marker* mit einem erklärenden Satz.
- **[Später]** Tages-Check-in mit fünf Fragen (Müdigkeit, Schlafqualität, Muskelkater, Stress, Stimmung) und Markern (krank, Alkohol, Reise, Notiz).
- **[Später]** Schlafprotokoll manuell (unter 30 s): Bettzeit, Aufstehzeit, Qualität. Daraus Dauer, Regelmäßigkeit, Schlafschuld gegen selbst gesetzten Bedarf.
- **[Später]** Orthostatischer Test, weitere Körpermaße. Nachtmessung mit Gurt nur als Ausnahmefall mit niedriger Priorität; die Morgenmessung ist der Standard.
- **[Nicht]** Schlafphasen, „Stress“-Werte aus HRV, LF/HF-Verhältnis, Vorhersage von Verletzung oder Krankheit, Diagnose von Rhythmusstörungen.

### 3.4 Tests und Leistungsdiagnostik

Alle Tests sind geführt (Schritt für Schritt), zeigen vorab Sicherheitsfragen und Abbruchkriterien und enden mit Ergebnis, Unsicherheit und der Frage „Zonen aktualisieren?“.

| Test | Zweck | Status |
|---|---|---|
| HFmax-Feldtest (Laufen, Rad) | maximale Herzfrequenz, je Sportart getrennt | MVP |
| 30-min-Zeitfahren | Herzfrequenz an der anaeroben Schwelle (Mittel der letzten 20 min) | MVP |
| Rampentest mit DFA-α1 | aerobe Schwelle (α1 = 0,75) und anaerobe Schwelle (0,5) aus RR-Intervallen, als Schätzung gekennzeichnet; individuell gemischte Belege | Später |
| Sprechtest | Gegenprobe für die aerobe Schwelle | MVP |
| Rockport-Gehtest (1 Meile) | VO2max-Schätzung, solange nicht gelaufen wird | MVP |
| Cooper-Test / 2,4 km | VO2max-Schätzung bei freigegebener Intensität | Später |
| Passive VO2max-Schätzung | aus HF und Tempo flacher, gleichmäßiger Läufe | Später |
| Kritische Geschwindigkeit | aus 2–4 Maximalversuchen | Später |
| Fähigkeits-Benchmarks | frei definierbar (z. B. Hängezeit, Tragestrecke, Fersenheben) | MVP |
| Conconi-Test | – | Nicht (unzuverlässig) |

**Zonen [MVP]:** fünf Zonen, verankert an den beiden Schwellen, zusätzlich als Drei-Zonen-Sicht. Ohne Testergebnis Rückfall auf Prozent der Herzfrequenzreserve, dann Prozent von HFmax (Tanaka-Formel als Startwert). Zonen sind je Sportart, datiert, frei editierbar und zeigen ihre Quelle.

**Trainingslast [MVP]:** Banister-TRIMP sekundengenau, Session-RPE × Minuten als sportartübergreifende Größe, daraus Fitness/Ermüdung/Form (42- und 7-Tage-Mittel) rein beschreibend. **[Nicht]** Akut-Chronisch-Verhältnis (ACWR) als Warnsignal.

### 3.5 Pläne, Phasen und Fähigkeiten

Die App ist Plan-*Editor* und Plan-*Begleiter*. Sie erzeugt im MVP keine Pläne selbst.

- **[MVP]** Struktur **Ziel → Plan → Phase → Woche → geplante Einheit**.
  - *Phase:* Name, Zielsetzung, Dauerspanne, Ein- und Austrittskriterien als abhakbare Bedingungen, Gewichtung der Fähigkeiten.
  - *Woche:* Typ (Belastung, Erholung, Tapering, Wettkampf) und Sollwerte, z. B. Laufminuten, Stoßbelastungs-Minuten, aerobe Minuten, Höhenmeter, Krafteinheiten, längste Einheit.
  - *Geplante Einheit:* Fähigkeits-Tags, Schrittfolge (Ausdauer) oder Satzvorgaben (Kraft), Priorität, Zeitfenster, in dem sie verschoben werden darf.
- **[MVP]** Alles ist editierbar: Einheiten verschieben, tauschen, überspringen; Wochen und Phasen strecken oder kürzen. Vorlagen werden beim Anwenden kopiert, Änderungen bleiben in der Kopie, jede Änderung landet im Änderungsprotokoll.
- **[MVP]** **Plan-Import und -Export** in einem dokumentierten, versionierten Textformat (JSON mit veröffentlichtem JSON-Schema und Beispielen). Pläne entstehen mit einem KI-Assistenten oder von Hand; das Format ist deshalb so gebaut, dass ein Sprachmodell es anhand des Schemas zuverlässig schreiben kann. Beim Import prüft die App gegen das Schema und zeigt vor dem Übernehmen, was sich gegenüber dem bestehenden Plan ändert.
- **[MVP]** **Auswertungs-Export** für einen wählbaren Zeitraum: kompakte Zusammenfassung (Soll-Ist, Kennzahlen, Check-ins, Schmerzeinträge) als Text/JSON zum Weitergeben an den Assistenten oder Trainer, der den Plan fortschreibt.
- **[MVP]** Soll-Ist-Vergleich neutral formuliert („4 von 5 geplanten Einheiten“), verknüpft geplante und tatsächliche Einheit.
- **[MVP]** **Fähigkeitenmodell:** frei erweiterbare Liste (Vorschlag: aerobe Basis, Schwelle, VO2max, Ermüdungsresistenz, Maximalkraft, Kraftausdauer, Zugkraft, Griff, Tragen, Sprungkraft, Beweglichkeit, Technik). Jede Fähigkeit hat einen oder zwei messbare Indikatoren, deren Verlauf über die Zeit gezeigt wird.
- **[MVP]** Modus „krank / Reise / Pause“ hält Plan und Zielfristen an.
- **[Später]** Automatisches Umplanen nach Ausfällen, Hinweise zur Verträglichkeit von Kraft und Ausdauer (z. B. Abstand zwischen hartem Lauf und schwerem Beintraining).

### 3.6 Ziele

- **[MVP]** Ein Ziel ist: Messgröße, Vergleich, Zielwert, Zeitfenster (auch „n von m“, z. B. 6 von 7 Nächten), optional Stichtag. Auswertung täglich.
- **[MVP]** Zieltypen: Prozessziele (Einheiten je Woche), Leistungsziele (Wert einer Kennzahl oder eines Benchmarks), Ereignisziele (Wettkampf mit Datum, Distanz, Höhenmetern, Zeitlimits).
- **[MVP]** Ereignisziele haben **Meilensteine** (prüfbare Zwischenstände mit Zieldatum) und verknüpfte **Ausweichziele**. Bei verfehltem Meilenstein schlägt die App Optionen vor; entschieden wird vom Nutzer.
- **[MVP]** Langzeitansicht: Verlauf jeder Zielgröße über Monate und Jahre, abgeschlossene Ziele bleiben als Historie erhalten.
- **[Nicht]** Streaks, Punkte, Abzeichen, Schuld-Benachrichtigungen.

### 3.7 Belastungssteuerung und Verletzungsprävention

Die App weist darauf hin, wenn die Laufbelastung sprunghaft steigt. Hinweise zeigen ihre Begründung, die Schwellen sind editierbar, und sie blockieren nichts. Nur selbst eingetragene Vorgaben (z. B. vom Physiotherapeuten) wirken als harte Grenze.

Für solche Hinweise kursieren drei bekannte Regeln. Die App nutzt nur die, für die es Belege gibt:

| Regel | Belege | In der App |
|---|---|---|
| **Einzelner Lauf deutlich länger als gewohnt** | Kohortenstudie mit über 5.000 Läufern: Verletzungsrisiko steigt, wenn ein Lauf den längsten der letzten 30 Tage um mehr als 10 % übertrifft | **Hinweis** ab +10 %, deutlicher Hinweis ab +30 %. Beispiel: längster Lauf im letzten Monat 5 km → Hinweis ab 5,5 km, deutlich ab 6,5 km |
| **Wochenumfang höchstens 10 % steigern** | Kontrollierte Studie: keine weniger Verletzungen als ohne die Regel | kein Hinweis; die Wochensteigerung wird nur als Zahl gezeigt |
| **Akut-Chronisch-Verhältnis** (Last der letzten Woche geteilt durch den Schnitt der letzten vier) | Methodisch widerlegt: rechnerische Scheinzusammenhänge, kein Ursachennachweis | wird nicht verwendet |

- **[MVP]** Hinweis bei Einzellauf-Sprung wie in der Tabelle; gemessen wird im Wiedereinstieg in Laufminuten statt Kilometern.
- **[MVP]** Hinweis, wenn der Laufumfang zweier Wochen den der beiden Wochen davor um mehr als 30 % übersteigt (im Wiedereinstieg 20 %). Schwächer belegt als der Einzellauf-Sprung.
- **[MVP]** Getrennte Budgets für **Stoßbelastung** (Laufen, Springen) und **aerobe Minuten** (inklusive Rad, Rudern, Steigungsgehen), weil Alternativtraining die Ausdauer aufbaut, aber nicht die Belastbarkeit von Knochen und Sehnen.
- **[MVP]** Schmerz-Check-in nach Läufen (währenddessen, eine Stunde danach, am nächsten Morgen; 0–10, mit Ort) und Verlaufsansicht. Schwellen je selbst angelegtem Verletzungsprofil.
- **[MVP]** Eigene Einschränkungen mit Quelle und Ablaufdatum (z. B. „höchstens 3 Lauftage je Woche bis …“).
- **[Später]** Stufenleiter für den Wiedereinstieg (Geh-Lauf-Stufen, Aufstieg nach Kriterien), Bergab-Meter-Budget.
- **[Nicht]** Diagnose, Heilungsaussagen, Freigabe zum Laufen.

### 3.8 Auswertung

- **[MVP]** Eine gemeinsame Zeitleiste aller Einheiten und Messungen.
- **[MVP]** Jede Kennzahl grafisch *und* numerisch: erst ein Satz und die Kernzahlen, dann das Diagramm. Zeiträume 7 Tage bis „alles“, Vergleich zweier Zeiträume.
- **[MVP]** Kerndiagramme: HF mit Zonen, Tempo und Höhe, RR-Verlauf, Last und Fitness/Ermüdung, 1RM-Verlauf, Sätze je Muskelgruppe, Kalender, Zielfortschritt.
- **[MVP]** Datenlücken bleiben als Lücken sichtbar, schlechte Signalqualität wird markiert.
- **[Später]** HRV-Basislinie mit Normalbereich, Schlafregelmäßigkeit, Poincaré-Diagramm, Frequenzanalyse, Auswertung von Markern („Tage mit/ohne“).

### 3.9 Lernen

- **[MVP]** Drei Ebenen je Kennzahl: eine Zeile am Wert, ein Info-Blatt (Formel, typischer Fehler), ein Glossar-Artikel. Jeder Artikel trägt eine Evidenz-Einstufung (stark, mittel, schwach, Modellschätzung).
- **[MVP]** Übungsanleitungen aus dem Katalog. Eigene Texte auf Deutsch und Englisch.

## 4. Import, Export, Backup

| Format | Export | Import |
|---|---|---|
| Vollbackup (ZIP: Manifest mit Prüfsummen, JSONL je Datentyp, Binärserien, Einstellungen) | MVP | MVP |
| Einstellungen (JSON) | MVP | MVP |
| Pläne und Vorlagen (JSON) | MVP | MVP |
| Krafttraining (eigenes CSV/JSON) | MVP | MVP |
| GPX 1.1 mit Herzfrequenz (auch direkt „in OsmAnd öffnen“) | MVP | Später |
| Auswertungs-Zusammenfassung für einen Zeitraum (Text/JSON) | MVP | – |
| FIT mit RR-Intervallen (eigener Encoder) | Später | Später |
| RR-Textdatei (Kubios-kompatibel), Einheit als CSV | MVP | – |
| Strong/Hevy-CSV, Polar-Flow-Export, Strava-Export | – | Später |
| Health Connect | – | Später, optional |

- **[MVP]** Automatisches tägliches Backup in einen frei gewählten Ordner (funktioniert mit Syncthing oder Nextcloud-Ordnersync), optional mit Passphrase verschlüsselt.
- **[MVP]** Wiederherstellen ersetzt alles oder führt anhand eindeutiger IDs zusammen. Das Format ist versioniert und dokumentiert; ältere Backups bleiben lesbar.
- **[MVP]** Backup-Status sichtbar auf der Datenseite, dezenter Hinweis bei veraltetem Backup.

## 5. Sensoren und Plattform

- **Anbindung über Standard-Bluetooth-Profile** (Herzfrequenzdienst mit RR-Intervallen, Batterie, Geräteinfo), nicht über das Polar-SDK. So funktioniert jeder Brustgurt, die App bleibt vollständig quelloffen, und für HF, HRV und DFA-α1 genügt das.
- **[Später]** Polar-Extras (EKG 130 Hz, Beschleunigung, interner Speicher des H10) als eigenes Modul. Mit der MIT-Lizenz wäre dafür auch das Polar-SDK rechtlich möglich; es ist aber nicht quelloffen, deshalb bleibt eine eigene Implementierung die bevorzugte Variante.
- **Kopplung** über den Android-Gerätemanager für Begleitgeräte; automatische Wiederverbindung mit Wartezeiten. Bei Verbindungsabbruch zeigt die App „––“ statt des letzten Werts, warnt einmal und protokolliert die Lücke.
- **Aufzeichnungsdienst** als Vordergrunddienst (Typen: verbundenes Gerät, Gesundheit, bei GPS zusätzlich Standort), nur durch Nutzeraktion gestartet, mit Wakelock und Ausnahme von der Akku-Optimierung.
- **Standort** direkt vom GPS-Empfänger (1 Hz), da GrapheneOS keine Google-Dienste hat. Rohpunkte werden gespeichert; Filterung, Glättung und Distanz sind abgeleitet.
- **GrapheneOS-Besonderheiten:** Die App erkennt abgeschaltete Sensor-Berechtigung (Barometer liefert dann Nullen) und automatisch abgeschaltetes Bluetooth und sagt es dem Nutzer. Speicherzugriff nur über die Systemauswahl.
- **Berechtigungen:** Die Build-Pipeline vergleicht das fertige Manifest mit einer gepflegten Liste, damit keine Bibliothek unbemerkt Berechtigungen einschleust. Internet steht derzeit nicht auf der Liste, weil es nicht gebraucht wird.
- **OsmAnd:** Fertige Strecken werden als GPX per Android-Intent übergeben. OsmAnd bietet zusätzlich eine Schnittstelle für andere Apps (GPX anzeigen und importieren, Aufzeichnung und Navigation steuern); welche Funktionen davon unter GrapheneOS zuverlässig laufen, wird vor der Live-Kopplung geprüft. Die GPS-Aufzeichnung selbst bleibt in der App, weil Tempo, Drift, Last und Warnregeln sekundengenaue, mit dem Puls synchrone Rohpunkte brauchen.
- **Benachrichtigung** während der Einheit als Live-Update mit Zeit, Distanz und Puls bzw. Pausentimer.

## 6. Bedienkonzept

**Navigation:** vier Bereiche nach Tätigkeit, nicht nach Sportart.

| Bereich | Inhalt |
|---|---|
| **Heute** | höchstens fünf Karten: geplante Einheit (Start / Tauschen / Auslassen), Wochenplan mit Soll-Ist, 7-Tage-Last, letzte Einheit, ein Ziel; später optional der Morgen-Check |
| **Training** | Kraft, Ausdauer, Test oder Messung starten; Vorlagen |
| **Auswertung** | Zeitleiste, Körper und Erholung, Ausdauer, Kraft, Fähigkeiten und Tests |
| **Plan** | Wochenansicht, Phasen, Ziele und Meilensteine |
| *Profil (Avatar)* | Zonen, Sensoren, Daten und Backup, Import/Export, Glossar, Einstellungen |

**Live-Bildschirme**

- *Kraft:* Satztabelle mit Vorwerten, ein Tipp bestätigt einen Satz, Eingabe über große Schrittknöpfe und eigenes Zahlenfeld (nie die Systemtastatur), Pausentimer startet automatisch und läuft als Benachrichtigung weiter.
- *Ausdauer:* wischbare Seiten (Daten, Runden, Zonen, Schritte der Einheit), Ziffern 64–160 sp, HF-Feld in Zonenfarbe plus Zonennummer, Berührungssperre nach Start, Pause und Stopp nur durch Gedrückthalten.
- *Tests und Messungen:* Vorab-Check, Stabilisierungsphase, Timer startet erst bei stabilem Signal, aktueller Schritt sehr groß, Vorwarnung vor jedem Wechsel.

**Gestaltung**

- Material 3 Expressive, dunkles Design als Standard (echtes Schwarz auf Live-Bildschirmen), optional kontraststarkes helles Design für Sonnenlicht.
- Feste, farbfehlsichtig geprüfte Datenfarben; Farbe nur dort, wo sie Bedeutung trägt; Zonen immer zusätzlich mit Nummer.
- Eine Hauptzahl je Karte in Tabellenziffern; Bewegung und Haptik nur für bedeutsame Momente (Satz fertig, Runde, Bestleistung).
- Deutsch und Englisch von Anfang an, metrische Einheiten.
- Ersteinrichtung in höchstens sechs überspringbaren Schritten; Berechtigungen werden erst abgefragt, wenn sie gebraucht werden.

## 7. Datenmodell (Überblick)

- **Katalog:** Übung (Messprofil, Muskeln, Lizenz/Autor), Variante, Muskelgruppe, Fähigkeit, Sportart.
- **Protokoll:** Einheit (Typ, Zeiten, Session-RPE, Verweis auf geplante Einheit) → Kraftübung → Satz; Ausdauer-Runden; Messung (Morgen-HRV, Test) mit Ergebnis und Qualität; Tages-Check-in; Schlaf; Körpermaß; Schmerzeintrag.
- **Zeitreihen:** RR, HF, GPS, Höhe als komprimierte 60-s-Blöcke (rund 15 MB je Jahr bei etwa 360 Trainingsstunden); EKG und Beschleunigung als optionale Dateien je Einheit.
- **Planung:** Ziel (mit Meilensteinen, Ausweichzielen) → Plan → Phase → Woche → geplante Einheit; Vorlage; Progressionsregel; Einschränkung; Änderungsprotokoll.
- **Profil:** Zonen (datiert, je Sportart), Schwellen, HFmax, Sensoren, Einstellungen.
- **Abgeleitet:** Tageskennzahlen und Bestleistungen als neu berechenbarer Zwischenspeicher mit Algorithmus-Version.
- Eindeutige IDs (UUIDv7), Zeiten in UTC plus Zeitzone, intern SI-Einheiten.

## 8. Technik

| Thema | Entscheidung | Alternative |
|---|---|---|
| Plattform | natives Kotlin mit Jetpack Compose | Kotlin Multiplatform, falls je ein Desktop-Client gewünscht ist |
| Android-Versionen | Ziel-SDK 37, Mindest-SDK 34 | – |
| Datenbank | Room (SQLite), keine zusätzliche Verschlüsselung der Datenbank | SQLDelight |
| Bluetooth | Kable oder Nordic Android-BLE-Library, eine serielle Befehlswarteschlange je Gerät | – |
| Diagramme | Vico für Übersichten, eigene Canvas-Diagramme für dichte Zeitreihen | KoalaPlot |
| Karte | keine eigene Karte: Streckenlinie in der App, Kartendarstellung in OsmAnd | eingebettete Karte (MapLibre), falls OsmAnd nicht reicht |
| Abhängigkeitsinjektion | Hilt | Metro |
| Lizenz | MIT für den Code; Übungskatalog (wger, CC BY-SA) als getrennte Datendatei mit Quellenangabe | Apache-2.0 |
| Neubau oder Fork | Neubau; Code darf aus OpenTracks und FatMaxxer (Apache-2.0) mit Nennung übernommen werden, aus FitoTrack und Gadgetbridge (GPL/AGPL) nicht, nur Ideen | – |
| Eine App oder mehrere | eine App mit einer Datenbank | – |

**Warum eine App:** „Heute“-Seite, Trainingslast, Soll-Ist-Vergleich und Warnregeln brauchen Kraft-, Ausdauer- und Erholungsdaten gemeinsam. Mehrere Apps müssten diese Daten über Prozessgrenzen teilen, was unter Android aufwendig und fehleranfällig ist, und jede bräuchte eigene Signatur und Updates. Die Unix-Idee wird stattdessen an zwei Stellen umgesetzt: nach außen über Dateiformate und Intents (Leitprinzip 7), nach innen über eigenständige Module. Die reinen Kotlin-Module für Algorithmen und Dateiformate sind so geschnitten, dass sie später als eigene Bibliotheken veröffentlicht oder in einem Kommandozeilenwerkzeug verwendet werden können.

**Modulschnitt:** Reine Kotlin-Module ohne Android für Datenmodell, Algorithmen (HRV, DFA-α1, Last, Zonen), Dateiformate und Zeitreihen. Sie sind in Sekunden testbar. Darüber Android-Module für Sensoren, Aufzeichnung, Datenhaltung, Backup und die Oberfläche je Funktionsbereich.

**Tests ohne Gerät:** simulierte und abgespielte Sensorquellen, Referenzdateien aus etablierten Bibliotheken (NeuroKit2, systole, FatMaxxer) als Prüfmaßstab für die Algorithmen, Screenshot-Tests, Emulator in der Pipeline.

## 9. Build, Release, Installation

- **Prüfung bei jedem Push:** Lint, Formatierung, Unit- und Screenshot-Tests, Prüfsummen der Abhängigkeiten, Manifest-Prüfung auf unerwünschte Berechtigungen.
- **Release** bei Tag `vX.Y.Z`: signiertes APK (nur arm64), SHA-256-Summen, Stückliste (SBOM) und Herkunftsnachweis als GitHub-Release. Tag = Versionsname, Tags werden nie verschoben.
- **Nightly** als Vorabversion mit eigener App-ID und eigenem Schlüssel, parallel installierbar.
- **Obtainium:** Link und Zertifikats-Fingerabdruck im README. Nightlies brauchen einen eigenen Obtainium-Eintrag.
- **Signaturschlüssel:** als verschlüsseltes Geheimnis in einer geschützten GitHub-Umgebung, zwei Offline-Kopien. Geht er verloren, sind Updates nur per Neuinstallation plus Backup-Wiederherstellung möglich.

## 10. Abgrenzung

Nicht Teil des Projekts: Cloud, Konten, soziale Funktionen, automatische Plangenerierung und Coaching, medizinische Aussagen, Ernährungstracking, Smartwatch-Begleit-App, Schlafphasen-Erkennung, eigene Kartendarstellung.

## 11. Vorschlag Etappen

| Etappe | Inhalt | Ergebnis |
|---|---|---|
| 0 | Projektgerüst, Pipeline, signiertes Release, Obtainium | leere App installiert und aktualisiert sich |
| 1 | Gurt koppeln, Aufzeichnungsdienst, Ausdauer-Einheit mit GPS und indoor, strukturierte Schritte mit Ansage, GPX an OsmAnd, Backup | erste echte Läufe und Geh-Lauf-Intervalle |
| 2 | Kraftprotokoll, Übungskatalog, Vorlagen | Krafttraining vollständig in der App |
| 3 | Ziele, Pläne, Phasen, Plan-Import mit Schema, Auswertungs-Export, Soll-Ist, Belastungshinweise, Schmerz-Check-in | Training läuft nach importiertem Plan |
| 4 | Tests (HFmax, Schwelle, Gehtest), Zonen, Trainingslast, VO2max, Fähigkeits-Verläufe | Leistungsdiagnostik |
| 5 | FIT, Importe (Format für eigene Altnotizen), Live-Kopplung mit OsmAnd | Ausbau |
| 6 | Zugabe: Morgenmessung mit HRV und Ruhepuls, Check-in, Schlafprotokoll, DFA-α1-Rampentest, Polar-Extras | Erholungsbild |

## 12. Offene Fragen

1. **Plan-Format:** Der erste Entwurf des JSON-Schemas entsteht vor Etappe 3 und wird an echten, mit dem Assistenten erzeugten Plänen erprobt.
2. **Gestaltung:** UI/UX-Konzept und Beispielscreens werden vor Beginn der Umsetzung abgestimmt.

## 13. Risiken und ungeprüfte Annahmen

Diese Punkte stammen aus den Berichten, sind dort aber nicht an Primärquellen bestätigt und müssen früh am Gerät geprüft werden:

- **H10-Firmware 4.x** führt verschlüsselte Kopplung ein; Drittanbieter-Apps melden vereinzelt Probleme. Ein Praxistest mit Gadgetbridge auf dem Zielgerät verlief problemlos, was das Risiko deutlich senkt. Zu prüfen bleibt in Etappe 1, ob RR-Intervalle über Stunden lückenlos ankommen (Gadgetbridge liest nur den Puls).
- **OsmAnd-Schnittstelle:** Funktionsumfang und Verhalten unter GrapheneOS sind nicht geprüft; die einfache GPX-Übergabe hängt davon nicht ab.
- **DFA-α1:** Die Übereinstimmung mit Laborschwellen ist auf Gruppenebene ordentlich, individuell gemischt; zwei Implementierungen lieferten auf denselben Daten deutlich verschiedene Werte. Der eigene Algorithmus muss gegen Kubios-Ausgaben geprüft werden.
- **Live-Updates und Speicherschutz** (Memory Tagging) unter GrapheneOS sind nicht verifiziert.
- **Health Connect** ohne Google-Dienste auf GrapheneOS: nur Drittangaben.
- **Bibliotheksversionen** (Kotlin 2.4/2.5, Hilt, Room 3) und ihre gegenseitige Verträglichkeit sind beim Projektstart zu prüfen.
- **Schwellenwerte ohne Studienbeleg**, die als editierbare Voreinstellung gelten: 60-Tage-Normalbereich, 5-%-Artefaktgrenze, Zonengrenzen, HF-Drift-Bänder, Phasen- und Benchmark-Richtwerte.
- **wger-Daten** stehen unter CC BY-SA und bleiben auch in einer MIT-App unter dieser Lizenz; sie werden als getrennte Datei mit Quellenangabe ausgeliefert. Bilder haben Einzellizenzen; zunächst werden nur Texte übernommen.
- Lizenzbewertungen (Polar-SDK, Garmin-FIT-SDK, CC BY-SA neben MIT) sind keine Rechtsberatung.
