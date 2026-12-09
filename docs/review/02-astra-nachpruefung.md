# Athlete v0.4 · Zweite Nachprüfung

**Ja zum Start von Etappe 0.** Signiertes Update und synthetischer Planimport haben überprüfbare Ziele. Vor Abschluss dieser Etappe brauchen insbesondere die Importfälle N1 und N2 verbindliche Soll-Ergebnisse. Vor echten Aufzeichnungen müssen die Fehlerpfade N3 und N4 auf dem Zielgerät bestehen. Die Trainingswoche ist als MVP für eine Person mit Agenten plausibel, der gesamte mit MVP markierte Umfang dagegen kein verlässliches erstes Lieferziel.

## Abgleich mit Runde eins

Die beiden Reviewdateien enthalten **27** eigenständige IDs einschließlich D3. „Gelöst“ bewertet die Spezifikation des ursprünglichen Einwands. Geräte-, Build- und Nutzertests stehen aus.

| ID | Status | Beleg aus v0.4 und Urteil |
|---|---|---|
| D1 | gelöst | §3.5 „im Namensraum des Plans einmalig internen IDs zu“ und „exportiert sie unverändert“ sichern die Identität einschließlich eigener Katalogeinträge. Ein Schlüsselwechsel ist damit ein Objektwechsel. |
| D2 | teilweise | §3.5 „je Feld drei Stände“ und §3.4 „gültige Vorgabe als Soll-Fassung“ schützen den Grundfall. Objektkonflikte, Wiederholung nach lokaler Änderung und Inhalt der Soll-Fassung bleiben offen (N1–2). |
| D3 | teilweise | §3.4 „Mehrteilige oder zusammengelegte Termine werden ausdrücklich zugeordnet“ verlangt mehrere Bezüge, §7 speichert nur „Termin-ID und angeheftete Soll-Fassung“ (N2). |
| B1 | teilweise | §5.2 „höchstens 5 Sekunden bereits *empfangener* Daten“ und Verdichtung nach Sicherung lösen den Blockgrößenfehler. Bei anhaltendem Schreibfehler bleibt die Zusage unbeschränkt (N3). |
| B2 | teilweise | §4 „Umgeschaltet wird erst nach Erfolg“ schützt den Vorbestand. Versionsvertrag, Ersetzen und Bedeutung von „Löschungen werden berücksichtigt“ fehlen (N4). |
| B3 | teilweise | §5.1 „null bis mehrere RR-Werte“ und „monotone Empfangszeit“ stimmen mit dem Review überein. „So funktioniert jeder Gurt“ überschreitet die benannte Schnittstelle (N5). |
| B4 | teilweise | §5.2 „verbundenes Gerät für den Gurt, zusätzlich Standort für Outdoor“ lässt den ausdrücklich geforderten Test indoor ohne Gurt offen (N5). |
| B5 | teilweise | §5.3 „Ein Fix je Sekunde ist angefordert, nicht garantiert“ und die Uhranker lösen das Zeitproblem. „Je Fix … Luftdruck“ vermischt unabhängige Messzeitpunkte (N5). |
| B6 | gelöst | §7 „Eingangsrevisionen, Parameter, Algorithmus-Version und Gültigkeitszeitraum“ sowie §3.8 „damalige oder die heutige Einstellung“ machen die Neuberechnung nachvollziehbar. |
| B7 | teilweise | §4 „HF nur als Erweiterung“ und „Lücken in Begleitdatei“ benennen Verluste. HF-Namensraum, RR-Einheit und Inhalt des MVP-Ausschnittsexports fehlen (N10). |
| B8 | teilweise | §7 „Je Text und Sprache: Quelle, Autor, Lizenzfassung, Link, Bearbeitungsvermerk“ regelt die Speicherung. Mitgabe bei Weitergabe von Texten fehlt in §4 (N11). |
| B9 | gelöst | §8 „nachdem ein verkleinerter, signierter Release-Build und ein Migrationstest gelaufen sind“ ersetzt ungeprüfte Versionszusagen durch einen Versuch. |
| B10 | teilweise | §9 „getrennte App-IDs und Schlüssel“ und §11 Updateprüfung sind konkret. Der Fingerabdruck „im README“ lässt den von Runde eins verlangten unabhängigen Erstnachweis offen (N11). |
| A1 | teilweise | §3.7 „mehr als 10 %“ und „Gruppenzusammenhang“ treffen Exposition und Grenze. Optionaler Kontext wird zur Pflicht *vor* zeitgesteuerten Läufen ohne Solldistanz (N6). |
| A2 | gelöst | §3.9 „Zwei Schwellen ergeben **drei** Bereiche“, Einzelanker, datierte Quellen, Grenzinklusion und getrennte Zeit ohne HF decken den konzeptionellen Befund ab. Freigabedaten siehe N8. |
| A3 | teilweise | §3.9 „Die beiden Lastgrößen werden nie addiert.“ Erhebungszeit, minutengenaue Dauerregel und Datenbasis der Lastmittel bleiben offen (N8). |
| A4 | teilweise | §3.9 „VO2max-Reihen sind nach Methode getrennt“ erhält die Messleistung. „HF am Ende“ lässt die Protokollbindung offen, die vermessene Meile aus v0.3 fehlt (N8). |
| A5 | teilweise | §3.2 „RIR bekannt und ≤ 3“ sowie „unbekannt“ sind prüfbar. Geeignete Profile, Bewegungsumfang, Einzelwiederholung und Drop-Gruppierung fehlen als Vergleichsregeln (N7). |
| A6 | gelöst | §3.7 „gezählt nach aktiven Segmenten“ und „null bedeutet ausdrücklich beschwerdefrei“, §3.4 „nur Versuche derselben Fassung“ trennen Exposition, Beobachtung und Fähigkeitsnachweis. Segmentquelle siehe N6. |
| A7 | teilweise | §3.9 „im Vergleich der Hälften mit Vorzeichen“ bestimmt weder Richtung noch Bezugswert. „Ohne Messpaar kein Ergebnis“ ist korrekt, der Nachlauf fehlt (N8). |
| A8 | teilweise | §3.11 „experimentelle Ansicht mit versioniertem Verfahren“ begrenzt die Aussage, benennt aber die zu versionierenden RR- und Kreuzungsregeln nicht (N9). |
| A9 | teilweise | §3.11 „Zunächst nur als Verlauf“ ist tragfähig. Für die spätere Basislinie fehlen separate Referenztage, Transformation und Streuung (N9). |
| C1 | gelöst | §6 „per Wischen *und* per Schaltfläche“, „sichtbare Entriegelung“ und „Bestätigung ist rücknehmbar“ machen die kritischen Live-Aktionen erreichbar. |
| C2 | teilweise | §6 „alle früheren Sätze dieser Variante“, §3.8 „Weitere Reihen werden gezielt zugeschaltet“ und „Export genau dieses Ausschnitts“ erhalten Expertentiefe. Roh-/Filterumschaltung und ein Weg ohne Diagrammpunkt fehlen (N10). |
| E1 | teilweise | §11 „Der MVP endet mit Etappe 3“ definiert ein Ende. Benchmark-Verläufe stehen gleichzeitig in MVP und Etappe 4, weitere Pflichtfunktionen gehen über die Wochenabnahme hinaus (N12). |
| E2 | gelöst | §3.3 „Vergangene Einheiten ohne Sensordaten manuell anlegen“ und §7 „Korrekturen als eigene Schicht mit Verlauf“ decken den Bearbeitungsweg ab. Mehrfachzuordnung beim Teilen siehe N2. |
| F1 | gelöst | §3.9 „nie automatisch“, §3.4 „Feste Ereignisdaten bleiben fest“ und §3.5 „Standort, Beschwerden und Freitext … ausgeklammert“ lösen die ursprünglichen Gegensätze. |
| F2 | gelöst | §3.10 „Herkunft … untersuchte Gruppe, Gütemaß mit Einheit, Grenzen“ und §1 „kein individueller Fehler bekannt“ trennen Herkunft und Unsicherheit. |

## Änderungsbedarf

**N1 · blocker · §§3.5, 7, 11 · Importentscheidungen.** Drei konkrete Durchläufe für Etappe 0:

1. **Verschoben und absolviert.** Basis 7 enthält Dienstag und vier Intervalle. Lokal auf Mittwoch verschieben, starten, vier absolvieren. Extern gegen 7 fünf Intervalle setzen, Datum Dienstag unverändert lassen. Der Drei-Wege-Vergleich ergibt Mittwoch und fünf Intervalle im aktuellen Plan, historisch Mittwoch und vier. Das inhaltliche Ergebnis folgt aus §§3.4–3.5. Offen bleibt, ob die Wochenbilanz nach dem Import vier von vier oder vier von fünf zeigt (N2).
2. **Umbenannter Schlüssel im Snapshot.** Basis und lokaler Bestand enthalten den absolvierten Termin `run-b`. Eingehend fehlt er, dafür erscheint `lauf-b` am selben Datum. Bestimmt sind ein neuer Schlüssel und ein Archivierungsvorschlag für den alten. Es gibt keinen Beleg für Gleichheit. Wer beides übernimmt, kann einen neuen offenen Termin neben dem absolvierten erhalten. Unbestimmt ist, wie die Vorschau diese Folge zeigt und wie der Nutzer die irrtümliche Ersetzung korrigiert.
3. **Patch gegen alte Revision.** In 7 ist Dienstag geplant, lokal in 8 Donnerstag. Patch gegen 7 setzt Freitag. Bei vorhandener 7 ist dies ein Feldkonflikt; eine unabhängige Laständerung ist übernehmbar. Fehlt 7 nach einem Restore, lässt sich nicht einmal bestimmen, *welche* Felder Konflikte sind. „Der Nutzer entscheidet je Konflikt“ liefert dafür kein Ergebnis. Nach Übernahme und erneutem lokalen Verschieben ist außerdem unklar, woran die App dieselbe bereits angewandte Änderung erkennt.

**Textvorschlag:** „Jeder Export bezeichnet einen unveränderlichen Basisstand auch nach Restore oder Verzweigung eindeutig, etwa durch eine Revisions-ID mit Inhaltshash. Der Erst-Snapshot kennzeichnet eine leere Basis. Einseitige Änderungen werden vorgeschlagen, gleiche Änderungen zusammengefasst, verschiedene Änderungen am selben Feld sowie Entfernen gegen Bearbeiten erfordern eine Wahl. Bei unbekannter Basis bleiben alle betroffenen Änderungen unbestätigt; die Vorschau bietet einen neuen Export als Arbeitsgrundlage an. Neue Schlüssel erzeugen neue Objekte. Archivierung plus Neuanlage zeigt die Folgen für offene und absolvierte Termine. Bei versehentlicher Umbenennung lässt sich der Import abbrechen und mit dem ursprünglichen Schlüssel wiederholen. Übernommene Dokumente sind anhand einer gespeicherten Identität wiedererkennbar; erneutes Einlesen erzeugt auch nach lokalen Änderungen keine Revision. Validierungsfehler enthalten stabilen Code, JSON-Pointer ins tatsächliche Dokument (bei Patch z. B. /operations/0/value) und den erwarteten Typ, Wertebereich oder Referenznamensraum. Konflikte sind gültige Änderungen mit Entscheidungsbedarf.“

**N2 · blocker · §§3.3–3.6, 7 · Historisches Soll und Zuordnung.** Die Antworttabelle nennt Schritte, Ziele, Tags, Datum und Planrevision ausdrücklich. In der Spezifikation könnte eine Implementierung nur die IDs speichern und später geänderte Ziele auflösen. Beim Teilen, Zusammenlegen und nachträglichen Zuordnen fehlt sogar der eindeutige Startzustand.

**Textvorschlag:** „Je Zuordnung speichern wir Termin-ID, Planrevision, lokales Datum mit Zeitzone, gültige Schritte oder Satzvorgaben samt Einheiten sowie die damaligen Ziele und Fähigkeitsbezüge als unveränderliche Fassung. Bei nachträglicher Zuordnung zeigt die App die gewählte historische Fassung zur Bestätigung. Korrekturen der Zuordnung bleiben rücknehmbar. Die historische Wochenbilanz bewertet absolvierte Anteile gegen diese Fassung. Split und Merge erhalten Zuordnungen je Abschnitt bzw. Satz; Ist-Minuten werden genau einmal summiert.“

**N3 · important · §§1, 5.2, 11 · Verlustgrenze bei Rückstau.** „Kurze Transaktionen“ begrenzt weder das Alter eines einzelnen ungeflushten Samples in einer Pause noch die Warteschlange bei Speicherfehlern. Eine Warnung allein lässt den Verlust weiter wachsen. „Nie überschrieben“ sichert keine noch unbestätigte Eingabe.

**Textvorschlag:** „Die 5 s werden monoton ab Empfang bis zum erfolgreichen Commit gemessen, auch bei ausbleibendem Folgepaket. Ein bestätigter Satz ist gespeichert. Bei Schreibfehler oder überschrittener Schreibfrist wechselt die Anzeige zu ‚Aufzeichnung unterbrochen‘ mit letztem gesicherten Zeitpunkt; die 5-s-Zusage gilt für Prozessabbruch bei funktionierendem Speicher. UI-Neustart übernimmt den laufenden Dienst. Nach Geräte-Neustart oder bewusstem System-Stopp ist Fortsetzen manuell. Abnahme mit Referenzsequenz bei geringer Ereignisrate, unter Last und während Verdichtung; vollen Speicher und Neustart separat prüfen.“

**N4 · important · §4 · Sicherung über Versionen und Löschungen.** v0.3 versprach tägliche automatische Sicherung im gewählten Ordner, lesbare ältere Backups und ausdrücklich Ersetzen oder Zusammenführen. In v0.4 bleibt „geplante Sicherung“ ohne Rhythmus. Derselbe Schlüssel kann in einer alten Sicherung aktiv und lokal gelöscht sein. Ein blindes Zusammenführen stellt gelöschte Beschwerden wieder her.

**Textvorschlag:** „Auf Wunsch täglich in den gewählten Ordner sichern; letzten Erfolg und überfällige Sicherung anzeigen. Das Manifest enthält Format- und Codecversionen, Größen und Prüfsummen. Unterstützte ältere Versionen werden im getrennten Bestand migriert; unbekannte Versionen werden vor Umschaltung abgelehnt. Auf frischer Installation vollständig wiederherstellen, bei vorhandenen Daten Ersetzen nach Vorschau. Zusammenführen erst freigeben, wenn Löschmarker ohne Nutzinhalt, abweichende Revisionen und deren Referenzen atomar geprüft werden. Keine stille Wiederherstellung lokal gelöschter Objekte. Test mit altem Backup, lokal gelöschter Einheit und laufender Aufnahme; Bestandswechsel erst nach Abschluss der Aufnahme.“

**N5 · important · §§5.1–5.3 · Tatsächliche Messquellen und Betriebsarten.** Ein HRS-Parser begründet keine Zusage für jeden Gurt. Ein barometrischer Wert kann älter als der GNSS-Fix sein. Indoor ohne Sensor ist für Zeitintervalle ein normaler Nutzungspfad, dem die beschriebene Diensttypkombination fehlt.

**Textvorschlag:** „Gurte mit kompatiblem BLE-Herzfrequenzdienst können HF liefern; Referenzgerät ist der H10. Android-Standortfixes und optionale Barometerwerte werden jeweils mit ihrem eigenen monotonen Messzeitpunkt gespeichert. Für Indoor ohne Gurt wird der Timerbetrieb bei gesperrtem Display auf dem Zielgerät separat abgenommen. Die Betriebsart braucht weder Standort noch eine vorgetäuschte Geräteverbindung.“

**N6 · important · §§3.1, 3.4, 3.7 · Vergleich vor dem Lauf.** Ein Plan mit sechsmal zwei Minuten Laufen und einer Minute Gehen hat weder Solldistanz noch zwingend typisierte Schritte. Die App könnte aus der Zeit Kilometer erfinden oder Gehstrecke als Laufdistanz behandeln. Vollständigkeit einer lokalen 30-Tage-Historie lässt sich aus einem leeren Tag nicht ableiten.

**Textvorschlag:** „Der Vergleich ist optional. Vorher verwenden wir nur eine ausdrücklich bekannte, als geplant bezeichnete Laufdistanz, nachher die erfasste oder nachgetragene Laufdistanz. Für den gewählten Lauf zählen nur frühere Läufe im vorangegangenen 30-Tage-Fenster. Geh-/Laufsegmente tragen eine Bewegungsart; fehlt eine trennbare Laufdistanz, entfällt der Studienvergleich. Die Referenz nennt Datum und dokumentierte Abdeckung. Bei unbekannter oder unvollständiger Historie entfällt der Prozenthinweis. Exakt +10 % löst keinen Studienhinweis aus.“

**N7 · important · §§3.2, 13 · Vergleichbare Kraftwerte.** 80 kg × 1 mit RIR 3 belegen eine gehobene Last, keine gemessene Maximalkraft. Epley ergäbe gleichzeitig 82,7 kg. „Lastbasiert“ umfasst auch Tragen über Distanz. Drei Drop-Teilsätze können die Wochenzählung gegenüber einem einzigen Arbeitssatz verdreifachen.

**Textvorschlag:** „Gemessene Einerleistung als Last × 1 mit RIR anzeigen. Epley standardmäßig bei 2–12 Wiederholungen und bekanntem RIR von 0 bis 3 für freigegebene Gewicht×Wdh.-Varianten berechnen; RIR filtert nur. Quellsatz, Lastkonvention, Gerät und Bewegungsumfang sind sichtbar. Last×Zeit, Gerätestufe und Unterstützung liefern ohne eigenes validiertes Lastmodell kein e1RM. Ein Arbeitssatz mit gruppierten Drop-Teilen zählt je Muskelbeteiligung einmal, nach dem RIR des letzten Teils; Aufwärmsätze sind ausgeschlossen. Fehlendes RIR bei Arbeitssätzen separat zählen. Geänderte Produktfilter werden mit dem Ergebnis versioniert.“

**N8 · important · §3.9 · Freigabe je Methode.** „Plausibel“, „ausreichend“ und „gleichmäßig“ sind keine gemeinsamen Testwerte. Zwei Maximalversuche können eine Gerade exakt bestimmen, ohne dass Residuen die Anpassung prüfen. Nach beendetem Recording fehlt regelmäßig das zweite HF-Messpaar.

**Textvorschlag:** „Vor Freigabe enthält jedes Methodenblatt Eingabedimensionen, zulässige Anker, Abdeckungsregel, ausgeschlossene Abschnitte und ein Zahlenbeispiel mit Lücke. Zonengrenzen teilen jede gültige Sekunde genau einmal zu; Einzelanker bleiben als solche sichtbar. Schwellentests benennen Zielschwelle und Protokoll. Rockport verlangt die vermessene Meile und die zur gewählten Originalgleichung passende HF-Erhebung; relative und absolute VO₂max tragen verschiedene Einheiten. Kritische Geschwindigkeit verlangt ein benanntes Modell und mindestens drei unterschiedlich lange Versuche für den Residuenvergleich. Session-RPE speichert Erhebungszeit und Dauer in Minuten einschließlich Satzpausen, ohne ausdrücklich pausierte Abschnitte. TRIMP benennt Sportart, Koeffizienten und Integration. Lastmittel verwenden jeweils dieselbe Lastreihe; fehlende Tage bleiben von bestätigten Ruhetagen unterscheidbar. Drift definiert Auswahl, Einheiten, Halbierung und Vorzeichen, etwa 100 × (Quotient zweite Hälfte / erste Hälfte − 1). HRR60 bietet nach Belastungsende eine freiwillige 60-s-Nachmessung und definiert das zulässige Messfenster.“

**N9 · nice-to-have · §3.11 · Freigabe der Zugabe.** Nach einem Protokollwechsel genügen eine neue Mindestanzahl und ein großes Fenster allein nicht für eine unabhängige Referenz.

**Textvorschlag:** „Bis zur Festlegung der Referenz nur Einzelverlauf. Vor Freigabe der Basislinie Wiederholbarkeit, Stabilisierung, gültige Tage, Mittelung von ln(RMSSD in ms), getrennte frühere Referenzperiode und robuste Streuung dokumentieren. DFA-α1 versioniert Fenster, Detrending, Artefaktbehandlung, Interpolation, Rampenprotokoll und Kreuzungsregel; bei fehlendem Schnitt kein Wert.“

**N10 · important · §§3.8, 4, 6 · Zugang zur Expertentiefe.** Satzhistorie, zuschaltbare Reihen, Formeln und Rohwerte bleiben gut erreichbar. Der vorgeschriebene Einstieg über einen Punkt versagt bei einer Datenlücke, einem Einzelwert oder Bedienung per Bildschirmleser. Der Export eines RR-Ausschnitts ist im MVP versprochen, die RR-Textdatei erst im Ausbau. „Heute“ bündelt zusätzlich zur Startaktion fünf Informationsblöcke und Fehler.

**Textvorschlag:** „Jede Detailansicht öffnet die Tabelle auch direkt, mit derselben Auswahl und umschaltbarer Roh-/Filteransicht. Ein Einzelwert braucht kein Diagramm. Der MVP exportiert die ausgewählten Tabellenzeilen einschließlich Einheiten, Zeitbasis, Filter und Lücken in dokumentiertem CSV; spezialisierter RR-Export und Export kompletter Einheiten folgen separat. GPX dokumentiert den HF-Namensraum, RR-Text die Einheit. Auf ‚Heute‘ bleiben Start/Fortsetzen und ein unmittelbar handlungsrelevanter Fehler bei großer Schrift zuerst erreichbar.“

**N11 · nice-to-have · §§4, 7–9 · Veröffentlichte Nachweise.** Das Datenmodell hält Herkunft fest, ohne die Attribution im exportierten Katalog vorzuschreiben. Ein Fingerabdruck im selben kompromittierbaren Repository prüft eine Erstinstallation nicht unabhängig.

**Textvorschlag:** „Jeder weitergegebene Katalogtext enthält die Attribution seiner Sprachfassung. Für jeden Kanal sind erwartetes Zertifikat und Obtainium-Auswahlfilter dokumentiert; der Erstinstallationsfingerabdruck ist zusätzlich über einen separat kontrollierten Weg prüfbar. Release-Tags sind geschützt.“

**N12 · important · §§3.2–3.8, 4, 11–12 · Umfang an der Wochenabnahme ausrichten.** Neben dem Kern verlangt der MVP einen deklarativen Regelinterpreter, Pause-Modus, Ausweichzielgraphen, Benchmark-Verläufe, Kraft-CSV-Rundlauf und Backup-Merge. Diese haben eigene Fehlerpfade. Umgekehrt beweist der frühe Restore aus Etappe 1 keine Wiederherstellung der erst später eingeführten Satzkorrekturen, Soll-Fassungen und Planrevisionen. §12 fragt noch nach dem Exportstandard, den §3.5 bereits festlegt.

**Textvorschlag:** „Etappe 3 besteht, wenn ein exportierter Plan nach lokalem Verschieben, absolviertem Kraft- und Geh-Lauf-Training sowie einer Korrektur extern geändert, erneut importiert, im Soll-Ist geprüft und vollständig auf frischer Installation wiederhergestellt wurde. Dort bleiben Ist-Daten, Korrekturen, Soll-Fassungen und erneuter Import gegen die alte Basis prüfbar. MVP enthält einfache Ziele und Phasen; automatische Bedingungen, Ausweichziele, Pause-Verschiebung, Benchmark-Verläufe, Kraftdatei-Rundlauf und Backup-Merge werden als Ausbau markiert. §3.5 gilt als vorläufiger Exportstandard, geprüft an der Musterwoche.“ Die Kennzeichnung muss auch an den jeweiligen Funktionslisten geändert werden.

## Fragen an die Umsetzung, nach Tragweite

1. Wie identifizieren zwei auseinanderentwickelte Installationen denselben Basisstand, und welche Entscheidung zeigt der Import bei fehlender Basis oder Entfernen gegen lokales Bearbeiten?
2. Gegen welche Soll-Fassung rechnet die Wochenbilanz nach Split, Zusammenlegung und nachträglicher Zuordnung? Kann ein bearbeiteter Termin erneut offen erscheinen?
3. Welcher persistente Zeitpunkt ist im Abbruchtest die Verlustgrenze, und wie erkennen Nutzer beim Laufen mit gesperrtem Display einen Schreibstopp?
4. Welche alten Backupfassungen werden migriert? Gehört Zusammenführen samt Löschkonflikten zwingend zur ersten Version oder genügt der geprüfte vollständige Restore?
5. Welche MVP-Markierungen gelten nach Abgleich mit der Wochenabnahme tatsächlich, insbesondere bei Benchmarks und Export eines Tabellenausschnitts?
6. Woher kommen Bewegungsart, Laufdistanz und bestätigte Abdeckung bei Geh-Lauf-Training? Welche Varianten und Drop-Gruppen sind im Kraftvergleich gleichwertig?
7. Welche Mindestanker, Zeitfenster und Fehlwerte stehen vor Freigabe jeder Ausbaukennzahl im Referenzbeispiel?
