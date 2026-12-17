# Athlete · Umsetzungsstand am 16. Dezember 2026

Abgleich von [Spezifikation, Abschnitt 11](SPEC.md#11-etappen), Android-App, Kernmodulen und offenen GitHub-Tickets. „Vorhanden“ beschreibt den Code. Die Abnahme mit Telefon und Brustgurt ist gesondert aufgeführt.

## Was schon funktioniert

| Etappe | Vorhanden |
| --- | --- |
| 0 | Build, getrennte Stable- und Nightly-Kanäle, Release-Pipeline, Planformat und Importtests |
| 1 und 1c | H10, Rohdaten, GPS, Zeitintervalle mit Offline-Ansagen, Nachtragen, Korrekturen, GPX, Sicherung und Wiederherstellung. Morgenmessung mit Verlauf, Basislinie, Befinden, Notizen und Ausblenden der Werte |
| 2 | Kraftprotokoll, Katalog, eigene Übungen, Supersätze, Vorlagen, Korrekturen, Bestleistungen und Datenaustausch. Frühere Trainings sind mit Vorschau direkt wiederholbar |
| 3 | Planbearbeitung, Import und Export, Phasen, Kalender, Ziele, Meilensteine, Soll-Ist, Wochenvorgaben, gespeicherte Wochen und Auswertungs-Export |
| 4 | Pulsbereiche, Feldtests, subjektive Last auch für Kraft, TRIMP, Lastmittel, Drift, Erholungspuls, Tempo bei ähnlichem Puls, Benchmarks mit Verläufen, Ausweichziele, Tagesnotizen, Pausen und Verschiebevorschau. Neu sind automatische Phasenbedingungen je Benchmark-Version, Friel-Zonen und der H10-Speicher |

**Etappe 4 ist im Code umgesetzt.** Die [Abnahme auf dem Zielgerät](acceptance-stage-4.md) steht aus. Insbesondere das Aufzeichnen außer Reichweite, die Wiederverbindung und die Übernahme aus dem H10-Speicher erfordern den echten Gurt. Der Stand von [#24](https://github.com/maltekeil/athlete/issues/24) ist damit im Code abgedeckt.

## Empfohlene Reihenfolge

1. **Aufzeichnung am Zielgerät prüfen.** Den Live-Puls zwischen den Sekundenwechseln, bei Kontaktverlust und nach Wiederverbindung beobachten. Dann längere Aufzeichnung mit Sperre, Akku und Speicher messen, Prozessabbruch und Datenverlustgrenze prüfen, GPS-Lücke und GPX in OsmAnd testen. Die Morgenmessung auch gesperrt und bei Abbruch prüfen. Siehe [Abnahme 1](acceptance-stage-1.md).
2. **Kraft und Plan zusammen testen.** Ein älteres Training auswählen, Last ändern, einen Satz zurücknehmen, die App neu öffnen und die fertige Einheit erneut verwenden. Danach den vollständigen Weg mit Planänderung, Reimport, Soll-Ist und Wiederherstellung auf frischer Installation durchspielen. Updates über Obtainium und Kanaltrennung dokumentieren. Siehe [Abnahme 2](acceptance-stage-2.md) und [Abnahme 3](acceptance-stage-3.md).
3. **Wochenabschluss und Zuordnung nachziehen.** Änderungskennzeichen über den Wochenwechsel erhalten, nachträglich zugeordnete oder entfernte Termine verständlich anzeigen, erste Anzeige und CSV nach dem Wochenwechsel absichern, Zählregeln im Hilfetext präzisieren. Siehe [#33](https://github.com/maltekeil/athlete/issues/33).
4. **Übrige MVP-Funktionen und Ausbau** anhand der folgenden Liste priorisieren. Die Geräteabnahme und optionale Erweiterungen sind unabhängig voneinander.

## Offene oder teilweise umgesetzte Punkte der Spezifikation

| Bereich | Was noch fehlt oder zu prüfen ist |
| --- | --- |
| Ausdauer · 3.1 und 5.3 | Runden erfassen und auswerten, Luftdruckreihe und Anstiegsberechnung ergänzen, Tempo- und Höhenverlauf durchgängig darstellen. Weitere Live-Ansichten für Verlauf, Runden und Schritte sowie eine Bediensperre prüfen. Später Distanzintervalle sowie Puls- und Tempoziele |
| Kraft · 3.2 und 3.11 | Krafttraining bleibt ohne Gurt. Körpergewicht ist an einer Einheit erfassbar, ein eigener Verlauf fehlt. Katalogumfang und Herkunft gegenüber dem ursprünglichen wger-Vorhaben klären. Optional regelbasierte Lastvorschläge |
| Plan und Belastung · 3.4 und 3.7 | Eigene zeitlich begrenzte Trainingsgrenzen mit Hinweisen, Vergleich zum längsten Lauf der letzten 30 Tage mit Prüfung der Datenabdeckung, Notizsuche in der Zeitleiste |
| Auswertung · 3.8, 3.10 und 4 | Direkte Tabellen mit Rohwerten, Filtern und CSV aus allen Details, separater RR-, EKG- und Beschleunigungs-Export je Einheit, Info-Blätter je Kennzahl auf Vollständigkeit prüfen |
| Weiterer Ausbau | Ganze Pläne mit Herkunft kopieren, Hinweise zur Kombination von Kraft und Ausdauer, Vergleich zweier Zeiträume, Untergrund, Bergabmeter, Sprungkontakte und zweisprachiges Glossar |
| Etappe 6 · optional | Schlafprotokoll und experimentelle DFA-α1-Ansicht. Die Morgenmessung wurde bereits vorgezogen |

**Etappe 5 entfällt.** Weitere Gurte und zusätzliche Dateiformate sind vorerst gestrichen. Das Zusammenführen von Sicherungen und die erweiterte OsmAnd-Anbindung bleiben ohne Termin zurückgestellt. Die bestehenden Sicherungsfunktionen und die GPX-Übergabe an OsmAnd bleiben erhalten.

**Offene Prüfungen aus Reviews.** [#9](https://github.com/maltekeil/athlete/issues/9) betrifft die Auswahl von RR-Korrekturen, Datumsachsen, Gesten und Diagrammleistung. [#16](https://github.com/maltekeil/athlete/issues/16) betrifft Tastatur, Eingabefelder und die bewusst beibehaltenen Grenzen der RR-Korrektur. Der dort erwähnte Test für Android vor Version 11 entfällt bei Mindestversion Android 14. Große Schrift, Querformat, Bildschirmleser und Bedienung im Freien gehören weiter zur Abnahme. Diese älteren Tickets vor einer Änderung am aktuellen Stand reproduzieren.
