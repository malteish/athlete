# Method sheet: heart-rate zones and time in zones

Method sheet in the sense of spec 3.9 ("Herzfrequenz-Bereiche"). Reference implementation: `core/training`
(`Zones.kt`); the worked example below is the unit test `ZonesTest.workedExample_byHand`. Background and sources:
research report [01](../research/01-endurance-physiology.md), sections 1.1 and 3.

| Part | Version | Constant |
|---|---|---|
| Zones and time in zones | 3 | `ZoneParams.VERSION` |

Changing a rule below requires bumping the version and updating this sheet.

## What the app does and does not do

- Zones are **entered or confirmed by the user** and never changed by the app. A test result that concerns zones
  (field-test peak, 30-min time trial, talk test) *offers* a new zone set with the new value; it is saved only when
  the user confirms (spec 3.9: "nie automatisch").
- Zones carry no judgement. Time in a zone is a count, not a target, and there is no colour that alone carries a
  meaning (spec 6).

## Inputs

A zone set belongs to one sport (running, walking, cycling, other) and is valid from a date. It is stored with its
source and protocol in words, and whether boundaries are lower or upper limits.

| Input | Unit | Allowed | Needed for |
|---|---|---|---|
| Sport-specific lactate threshold heart rate (LTHR) | bpm, whole | 60–230 | Friel, stored in the threshold 2 field |
| Threshold 1 (e.g. LT1/VT1, talk test) | bpm, whole | 60–230 | threshold zones |
| Threshold 2 (e.g. LT2, 30-min time trial) | bpm, whole | 60–230, above threshold 1 | threshold zones |
| Resting heart rate | bpm, whole | 30–100 | heart-rate reserve |
| Maximum heart rate | bpm, whole | 120–230 | heart-rate reserve, % of maximum |
| Source of the maximum | entered (lab, own value, observed peak) or Tanaka estimate | – | – |
| Age (only for the Tanaka estimate) | years | 18–81 (laboratory cross-validation cohort) | Tanaka |
| Scheme, or own percentages | % of the anchor, ascending, > 0 and ≤ 100; own percentages: one or two values | – | reserve and % maximum |
| Boundaries are | lower limits (default) or upper limits | – | all except Friel |
| Source, protocol | text | – | shown with the zones |
| Valid from | local date | – | which sessions use the set |

The resting heart rate can be taken over from the morning measurement: the screen shows the median of the valid
resting heart rates of the last 7 days with a measurement and offers it as the value. It is never filled in by
itself.

"Plausible" is fixed in numbers (product convention, not a study result): resting value 30–100 bpm, maximum
120–230 bpm, and for the heart-rate reserve the maximum at least 40 bpm above the resting value.

## Allowed anchors

| Anchor | Zones | Rule |
|---|---|---|
| Two thresholds | 3 zones below, between and above the two thresholds | [Seiler & Kjerland 2006](https://pubmed.ncbi.nlm.nih.gov/16430681/) |
| Friel | 7 zones for running or cycling | [Joe Friel, A Quick Guide to Setting Zones](https://www.trainingpeaks.com/learn/articles/joe-friel-s-quick-guide-to-setting-zones/) |
| One threshold | 2, shown as "only one threshold known" | – |
| Heart-rate reserve (Karvonen) | boundary = rest + p · (max − rest) | only with a plausible resting value and an *entered* plausible maximum; an estimated maximum is refused |
| Percent of maximum | boundary = p · max | entered maximum, or the Tanaka estimate marked as estimate with its date |
| none | no zones | – |

**Five zones** only through a named, published scheme the user picks (spec 3.9):

| Scheme | Anchor | Inner boundaries | Source |
|---|---|---|---|
| ACSM, % heart-rate reserve | reserve | 30, 40, 60, 90 % | Garber et al. 2011, *Med Sci Sports Exerc* 43(7):1341, Table 5 |
| ACSM, % maximum | % maximum | 57, 64, 77, 96 % | same |
| Edwards, % maximum | % maximum | 60, 70, 80, 90 % | Edwards 1993 |

**Own percentages** (without a scheme) are one or two values and so give two or three zones, like one or two
thresholds. Three or more own values are refused ("eigene Prozentwerte ergeben höchstens zwei Grenzen"), because
five zones exist only through a named scheme (spec 3.9). Version 1 refused exactly four values and let three or
five through; version 2 closes that (`ZonesTest.fiveZonesRequireANamedScheme`).

A scheme names the four inner boundaries. Zone 1 also holds everything below its first boundary and zone 5
everything above its last, so every value falls into exactly one zone (Edwards' lower edge of 50 % is therefore
not a separate zone). The threshold-anchored five-zone split proposed in research report 01, 3 is a design
proposal and is omitted.

**Friel zones** use a separate LTHR for each sport. For running, zones 2, 3, 4, 5a and 5b begin at
85, 90, 95, 100 and 103 percent. For cycling the corresponding values are 81, 90, 94, 100 and 103 percent.
Zone 1 covers all lower values. Zone 5c begins strictly above 106 percent for both sports. To cover whole bpm
without gaps, compare each pulse against the unrounded lower boundary, with the final boundary set to the
first integer strictly above 1.06 × LTHR. These boundaries are fixed for the scheme.

For example, at 150 bpm LTHR the first whole bpm in each successive zone after 1 is 128, 135, 143, 150,
155 and 160 for running, or 122, 135, 141, 150, 155 and 160 for cycling. 159 bpm still falls in 5b.
See `ZonesTest.frielZonesUseTheCorrectSportAndStrictFinalCut`.

**Tanaka estimate.** HRmax = 208 − 0.7 · age (Tanaka, Monahan & Seals 2001, *J Am Coll Cardiol* 37:153;
meta-analysis of 351 studies, 18 712 people, cross-validated in 514 apparently healthy adults aged 18–81).
The app rounds to whole bpm and marks the dated value as an estimate. The original paper reported standard
deviations of 7–11 bpm by age group in the laboratory cohort. An independent validation in 762 HERITAGE Family
Study participants reported a standard error of estimate of 11.4 bpm.
[Tanaka et al. 2001](https://pubmed.ncbi.nlm.nih.gov/11153730/), [Sarzynski et al. 2013](https://pubmed.ncbi.nlm.nih.gov/23913510/).

## Which set a session uses

The set of the session's sport with the latest valid-from date on or before the session's local date. The session
view names the set (date and source) it used, so a recomputed figure says which setting it rests on (spec 3.8).
Without a set for the sport there are no zones, and the view says so.

## Time in zones

- Only **active** time counts (between start or resume and pause or stop). Paused time is not counted.
- A valid value (heart rate above 0 with contact) holds until the next valid value if that follows within 5 s in
  the same active interval. That time belongs to the zone of the earlier value.
- A spacing above 5 s is a gap; a value of 0 or without contact is not valid. The last value of each active
  interval holds no time. All of this is **time without heart rate**, counted separately.
- So every active millisecond is either in exactly one zone or without heart rate, and the zone times add up to
  "Zeit mit gültiger Herzfrequenz" of the session summary (same rule).
- A value equal to a boundary falls in the upper zone when boundaries are lower limits ("ab 140"), in the lower
  zone when they are upper limits ("bis 140").

**How boundaries are shown.** Heart rate is recorded in whole bpm, so a zone is shown as its first and last whole
value, both inside the zone: with lower limits a boundary *b* starts the next zone at ⌈*b*⌉, with upper limits at
⌊*b*⌋ + 1. A reserve boundary of 143.99 bpm therefore reads "bis 143" and "144–…" in both readings, and never
"144,0" for a value that falls into the next zone. A zone between two boundaries inside the same whole bpm holds no
whole value and says so (`ZonesTest.wholeBpmRangesFollowInclusivity`).

**Coverage.** Zone times are always shown together with the time without heart rate; there is no minimum
coverage, because the figure is a plain count. Excluded: paused sections, gaps over 5 s, invalid values.

## Worked example (with a gap)

Zone set: running, threshold 1 = 140 bpm, threshold 2 = 165 bpm, boundaries are lower limits.
Zones: Z1 below 140, Z2 140–164, Z3 from 165.

Active time: 0–60 s and 90–120 s (paused 60–90 s), 90 s in total. Heart rate in bpm at second:

| s | 0 | 5 | 10 | 15 | 20 | 25 | 40 | 45 | 50 | 55 | 70 | 90 | 95 | 100 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| bpm | 130 | 138 | 140 | 150 | 165 | 170 | 160 | 139 | 0 | 145 | 120 | 166 | 164 | 164 |

| Pair | Spacing | Counted | Zone of earlier value |
|---|---|---|---|
| 0 → 5 | 5 s | 5 s | Z1 (130) |
| 5 → 10 | 5 s | 5 s | Z1 (138) |
| 10 → 15 | 5 s | 5 s | Z2 (140, lower limit) |
| 15 → 20 | 5 s | 5 s | Z2 (150) |
| 20 → 25 | 5 s | 5 s | Z3 (165) |
| 25 → 40 | 15 s | gap | – |
| 40 → 45 | 5 s | 5 s | Z2 (160) |
| 45 → 55 | 10 s (the 0 at 50 s is not valid) | gap | – |
| 55 | last value of the interval | 0 s | – |
| 70 | paused | ignored | – |
| 90 → 95 | 5 s | 5 s | Z3 (166) |
| 95 → 100 | 5 s | 5 s | Z2 (164) |
| 100 | last value of the interval | 0 s | – |

Result: **Z1 10 s, Z2 20 s, Z3 10 s, without heart rate 50 s**; 10 + 20 + 10 + 50 = 90 s active time.

With boundaries as upper limits, 140 moves to Z1 and 165 to Z2: Z1 15 s, Z2 20 s, Z3 5 s, without heart rate
50 s (`ZonesTest.workedExample_upperInclusive`).

Reserve example (`ZonesTest.heartRateReserveAcsm`): rest 50, maximum 190 (entered), ACSM reserve scheme:
boundaries 50 + 0.30 · 140 = 92, 106, 134 and 176 bpm.

Percent-of-maximum example (`ZonesTest.percentOfEstimatedMaxIsMarkedEstimated`): age 40, Tanaka 208 − 28 = 180
bpm (estimate), ACSM % maximum: 102.6, 115.2, 138.6 and 172.8 bpm, marked "geschätzt".

## Limits

- Thresholds vary widely as a share of the maximum (LT1 from about 65 % to over 85 % HRmax; Mann, Lamberts &
  Lambert 2013), so percentage zones can sit far from a person's thresholds.
- Heart rate lags behind effort by a minute or more, so short intervals show up in lower zones than the effort.
- The maximum differs by sport (cycling often 5–10 bpm lower than running), which is why zone sets are per sport.
