# Antwort auf das Review 01 (Spezifikation v0.3 → v0.4)

Alle 27 Befunde aus [`01-astra-review.md`](01-astra-review.md) wurden geprüft. Kein Befund wurde verworfen; bei einigen weicht die Umsetzung vom Textvorschlag ab.

| Befund | Entscheidung | Wo in v0.4 | Anmerkung |
|---|---|---|---|
| D1 Identität und Änderungsvertrag | übernommen | 3.5 | lesbare Schlüssel beim Erstimport, Katalogauszug im Export |
| D2 Import und lokale Arbeit | übernommen | 3.4, 3.5 | Snapshot und Patch, Drei-Stände-Vergleich, angeheftete Soll-Fassung |
| B1 5-s-Zusage | übernommen | 5.2, 7 | Zusage auf empfangene Daten eingegrenzt; Verdichten erst nach Sichern |
| B2 Wiederherstellung | übernommen | 4 | Verfahren für Sicherung und Wiederherstellung getrennt beschrieben |
| A1 Warnschwellen | übernommen | 3.7 | 30-%-Stufe und Zwei-Wochen-Regel gestrichen; Vergleich nur für Distanz; „methodisch widerlegt“ ersetzt |
| B3 Herzfrequenzdienst | übernommen | 5.1 | |
| B4 Diensttypen | übernommen | 5.2 | Typ „Gesundheit“ gestrichen, bis eine Funktion ihn begründet |
| B5 Zeitachse | übernommen | 5.3 | |
| B6 Reproduzierbarkeit | übernommen | 1, 7 | Speicherangabe entfernt, wird gemessen |
| D3 Kalender, Ziel, Nachweis | übernommen | 3.4, 3.6 | Plan verweist auf Ziele statt unter einem Ziel zu hängen |
| A2 Bereiche | übernommen | 3.9 | zwei Schwellen ergeben drei Bereiche |
| A3 Lastmodelle | übernommen | 3.9 | Lastgrößen getrennt, in den Ausbau verschoben |
| A4 Feldtests | übernommen | 3.9 | passive VO2max-Schätzung gestrichen |
| A5 Sätze und e1RM | übernommen | 3.2 | Fehlerband gestrichen; „harte Sätze“ als Zählregel |
| A6 Exposition, Schmerz, Fähigkeit | übernommen | 3.4, 3.7 | kein „Stoßbelastungs-Budget“ mehr, stattdessen getrennte Minutensummen |
| C1 Live-Bedienung | übernommen | 6 | eigenes Ziffernfeld bleibt, aber mit gleichwertiger Zugänglichkeit |
| C2 Expertentiefe | übernommen | 3.8, 6 | Tabellenansicht mit Rohwerten als fester Weg |
| E1 Umfang | übernommen | 11 | MVP endet mit Etappe 3 |
| E2 Nachtragen, Korrigieren | übernommen | 3.3 | eigener Abschnitt |
| B7 Austauschformate | übernommen | 4, 5.4 | FIT nur bei konkretem Empfänger |
| B8 Fremdmaterial | übernommen | 7, 8 | |
| B9 Versionen | übernommen | 8 | konkrete Versionsnummern aus der Spezifikation entfernt |
| B10 Signatur und Kanäle | übernommen | 9 | |
| A7 Drift, Erholungspuls | übernommen | 3.9 | |
| A8 DFA-α1 | übernommen | 3.11 | |
| A9 HRV-Basislinie | übernommen | 3.11 | Ampel gestrichen |
| F1 Widersprüche | übernommen | 1, 3.4, 3.5, 3.9, 5.4 | |
| F2 Evidenz und Unsicherheit | übernommen | 1, 3.10 | Evidenz-Abzeichen durch Herkunft und Gütemaß ersetzt |

## Antworten auf die Fragen an die Autorenschaft

1. **Soll-Fassung beim Start:** vollständige Vorgabe des Termins (Schritte bzw. Satzvorgaben mit Zielen, Fähigkeits-Tags, Datum, Planrevision). Für den Drei-Stände-Vergleich hält die App jede übernommene Revision vor und exportiert die Basisrevisionsnummer mit.
2. **Mindestanker je Auswertung:** noch nicht ausformuliert. Regel in v0.4: Fehlt ein Anker oder die Abdeckung, zeigt die App keinen Wert und nennt den Grund (3.7, 3.9). Die Tabelle je Kennzahl entsteht mit der jeweiligen Etappe.
3. **Zusagen nach Störungsart:** Prozessende und bewusster Stopp sind in 5.2 getrennt. Gerätestart und voller Datenträger sind dort nur knapp behandelt und brauchen bei der Umsetzung von Etappe 1 eigene Abnahmefälle.

## An die Projektverantwortung weitergegeben

Abschnitt 12 der Spezifikation: Vorauswahl bei Importkonflikten, Standardinhalt des Auswertungs-Exports, Bedarf an FIT.
