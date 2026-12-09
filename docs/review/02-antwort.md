# Antwort auf die Nachprüfung 02 (Spezifikation v0.4 → v0.5)

Urteil der Nachprüfung: Etappe 0 kann starten. Alle zwölf neuen Befunde wurden übernommen.

| Befund | Entscheidung | Wo in v0.5 | Anmerkung |
|---|---|---|---|
| N1 Importentscheidungen | übernommen | 3.5, 11 | Zusammenführungsregeln, unbekannte Basis, Schlüsselwechsel, Wiedererkennung; die drei Fälle sind Abnahme für Etappe 0. Bei Konflikten ist nichts vorausgewählt. |
| N2 Historisches Soll und Zuordnung | übernommen | 3.4 | Inhalt der Soll-Fassung im Wortlaut; Wochenbilanz gegen angeheftete Fassung; absolvierte Termine werden nicht wieder offen |
| N3 Verlustgrenze bei Rückstau | übernommen | 5.2, 11 | Messung je Messwert bis zum Speichern; Zustand „Aufzeichnung unterbrochen“ mit Vibration und Ansage |
| N4 Sicherung über Fassungen und Löschungen | übernommen | 4 | tägliche Sicherung wieder aufgenommen; im MVP nur vollständige Wiederherstellung bzw. Ersetzen; Zusammenführen im Ausbau |
| N5 Messquellen und Betriebsarten | übernommen | 5.1–5.3 | „jeder Gurt“ zurückgenommen; Luftdruck als eigene Reihe; Indoor ohne Gurt als eigener Betriebsfall |
| N6 Vergleich vor dem Lauf | übernommen | 3.1, 3.7 | Schritte tragen eine Bewegungsart; keine aus Zeit errechnete Distanz; genau 10 % löst nichts aus |
| N7 Vergleichbare Kraftwerte | übernommen | 3.2 | Einerleistung gesondert; Epley nur 2–12 Wdh. und nur Profil Gewicht×Wdh.; Drop-Teile zählen einmal |
| N8 Freigabe je Methode | übernommen | 3.9 | Methodenblatt als Freigabebedingung; Driftformel mit Vorzeichen; Nachmessung für den Erholungspuls |
| N9 Freigabe der Zugabe | übernommen | 3.11 | |
| N10 Zugang zur Expertentiefe | übernommen | 3.8, 4, 6 | Tabelle direkt erreichbar; Export ausgewählter Zeilen als CSV im MVP |
| N11 Veröffentlichte Nachweise | übernommen | 4, 9 | Der getrennt kontrollierte Weg für den Fingerabdruck ist noch zu benennen |
| N12 Umfang an der Abnahme ausrichten | übernommen | 3.4, 3.6, 4, 11, 12 | in den Ausbau verschoben: selbsterfüllende Phasenbedingungen, Ausweichziele, Pause-Verschiebung, Benchmark-Verläufe, Kraftdatei-Rundlauf, Zusammenführen von Sicherungen. Im MVP bleiben Benchmark-Erfassung als Liste und Pause-Marker. |

## Zu den Fragen an die Umsetzung

1. Basisstand: Revisions-ID mit Inhaltsprüfsumme (3.5).
2. Wochenbilanz: gegen die angeheftete Soll-Fassung; kein erneutes Öffnen (3.4).
3. Verlustgrenze: Empfang bis erfolgreiches Speichern je Messwert; Schreibstopp per Vibration und Ansage (5.2).
4. Ältere Sicherungen: unterstützte Fassungen werden migriert; die Liste entsteht mit der ersten Formatänderung. Zusammenführen ist Ausbau (4).
5. MVP-Markierungen: an Funktionslisten und Etappentabelle angeglichen (3.4, 3.6, 4, 11).
6. Bewegungsart je Schritt; Laufdistanz nur aus Laufsegmenten (3.1, 3.7). Gleichwertigkeit von Varianten bleibt eine Angabe am Katalogeintrag und ist für Etappe 2 auszuformulieren.
7. Mindestanker und Fenster stehen im jeweiligen Methodenblatt (3.9), das mit Etappe 4 entsteht.
