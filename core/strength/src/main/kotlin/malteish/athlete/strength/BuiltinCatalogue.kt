package malteish.athlete.strength

import malteish.athlete.plan.MeasurementProfile
import malteish.athlete.plan.MeasurementProfile.BODYWEIGHT_REPS
import malteish.athlete.plan.MeasurementProfile.DISTANCE_TIME
import malteish.athlete.plan.MeasurementProfile.DISTANCE_WEIGHT
import malteish.athlete.plan.MeasurementProfile.REPS
import malteish.athlete.plan.MeasurementProfile.TIME
import malteish.athlete.plan.MeasurementProfile.WEIGHT_REPS
import malteish.athlete.plan.MeasurementProfile.WEIGHT_TIME
import malteish.athlete.strength.LoadConvention.PER_SIDE
import malteish.athlete.strength.LoadConvention.TOTAL
import malteish.athlete.strength.Muscle.BACK
import malteish.athlete.strength.Muscle.BICEPS
import malteish.athlete.strength.Muscle.CALVES
import malteish.athlete.strength.Muscle.CHEST
import malteish.athlete.strength.Muscle.CORE
import malteish.athlete.strength.Muscle.FOREARMS
import malteish.athlete.strength.Muscle.GLUTES
import malteish.athlete.strength.Muscle.HAMSTRINGS
import malteish.athlete.strength.Muscle.LOWER_BACK
import malteish.athlete.strength.Muscle.QUADRICEPS
import malteish.athlete.strength.Muscle.SHOULDERS
import malteish.athlete.strength.Muscle.TRICEPS

/**
 * The exercises shipped with the app. Names and instructions were written for this project and are under its MIT
 * licence; no text is taken from another catalogue. References (`athlete:<id>`) are stable: never rename one,
 * archive it instead, because logged sets, templates and plans refer to it.
 *
 * The instructions describe the movement in a few sentences. They are not coaching and say nothing about how much
 * or how often (spec 1.5).
 */
object BuiltinCatalogue {
    const val SOURCE = "Athlete"
    const val AUTHOR = "Athlete contributors"
    const val LICENCE = "MIT"
    const val LINK = "https://github.com/maltekeil/athlete/blob/main/LICENSE"

    private fun e(
        id: String,
        en: String,
        de: String,
        profile: MeasurementProfile,
        convention: LoadConvention,
        primary: List<Muscle>,
        secondary: List<Muscle>,
        equipment: String?,
        howEn: String,
        howDe: String,
        variantOf: String? = null,
    ) = Exercise(
        ref = "$BUILTIN_NAMESPACE:$id",
        names = mapOf("en" to en, "de" to de),
        profile = profile,
        loadConvention = convention,
        primaryMuscles = primary,
        secondaryMuscles = secondary,
        equipment = equipment,
        variantOf = variantOf?.let { "$BUILTIN_NAMESPACE:$it" },
        instructions = mapOf(
            "en" to SourcedText(howEn, SOURCE, AUTHOR, LICENCE, LINK),
            "de" to SourcedText(howDe, SOURCE, AUTHOR, LICENCE, LINK),
        ),
    )

    val exercises: List<Exercise> = listOf(
        e(
            "squat", "Back squat", "Kniebeuge mit Langhantel", WEIGHT_REPS, TOTAL, listOf(QUADRICEPS, GLUTES), listOf(HAMSTRINGS, LOWER_BACK), "barbell",
            "Bar on the upper back, feet about shoulder width apart. Bend hips and knees together and sit down between your heels, knees following the toes. Keep the whole foot on the floor and stand up the same way.",
            "Stange auf dem oberen Rücken, Füße etwa schulterbreit. Hüfte und Knie gleichzeitig beugen und zwischen die Fersen absetzen, die Knie zeigen in Richtung der Zehen. Der ganze Fuß bleibt am Boden; auf demselben Weg aufstehen.",
        ),
        e(
            "front-squat", "Front squat", "Frontkniebeuge", WEIGHT_REPS, TOTAL, listOf(QUADRICEPS, GLUTES), listOf(CORE), "barbell",
            "Bar rests on the front of the shoulders, elbows high. Squat down with the upper body upright and stand up again without letting the elbows drop.",
            "Die Stange liegt vorne auf den Schultern, Ellbogen hoch. Mit aufrechtem Oberkörper in die Hocke gehen und wieder aufstehen, ohne dass die Ellbogen absinken.",
            variantOf = "squat",
        ),
        e(
            "goblet-squat", "Goblet squat", "Goblet-Kniebeuge", WEIGHT_REPS, TOTAL, listOf(QUADRICEPS, GLUTES), listOf(CORE), "dumbbell or kettlebell",
            "Hold one weight in front of the chest with both hands. Squat down between your knees, chest up, then stand up.",
            "Ein Gewicht mit beiden Händen vor der Brust halten. Zwischen die Knie in die Hocke gehen, Brust aufrecht, dann aufstehen.",
            variantOf = "squat",
        ),
        e(
            "deadlift", "Deadlift", "Kreuzheben", WEIGHT_REPS, TOTAL, listOf(GLUTES, HAMSTRINGS, LOWER_BACK), listOf(QUADRICEPS, BACK, FOREARMS), "barbell",
            "Bar over the middle of the foot. Grip it just outside the legs, brace the trunk and push the floor away until you stand upright. Lower the bar along the legs to the floor.",
            "Stange über der Fußmitte. Knapp außerhalb der Beine greifen, Rumpf anspannen und den Boden wegdrücken, bis du aufrecht stehst. Die Stange an den Beinen entlang zum Boden absenken.",
        ),
        e(
            "romanian-deadlift", "Romanian deadlift", "Rumänisches Kreuzheben", WEIGHT_REPS, TOTAL, listOf(HAMSTRINGS, GLUTES), listOf(LOWER_BACK, FOREARMS), "barbell",
            "Start standing with the bar in your hands. Push the hips back with slightly bent knees and lower the bar along the thighs while the back stays long, then return to standing.",
            "Aufrecht mit der Stange in den Händen beginnen. Mit leicht gebeugten Knien die Hüfte nach hinten schieben und die Stange an den Oberschenkeln entlang senken, der Rücken bleibt lang; dann wieder aufrichten.",
            variantOf = "deadlift",
        ),
        e(
            "bench-press", "Bench press", "Bankdrücken", WEIGHT_REPS, TOTAL, listOf(CHEST), listOf(TRICEPS, SHOULDERS), "barbell, bench",
            "Lie on the bench, eyes under the bar, feet on the floor. Lower the bar to the lower chest with control and press it back up. Use safety bars or a spotter.",
            "Auf der Bank liegen, Augen unter der Stange, Füße am Boden. Die Stange kontrolliert zur unteren Brust senken und wieder hochdrücken. Mit Sicherungsablage oder Hilfsperson arbeiten.",
        ),
        e(
            "incline-dumbbell-press", "Incline dumbbell press", "Schrägbankdrücken mit Kurzhanteln", WEIGHT_REPS, PER_SIDE, listOf(CHEST, SHOULDERS), listOf(TRICEPS), "dumbbells, incline bench",
            "Bench set to a moderate incline. Press both dumbbells up over the shoulders and lower them to the sides of the chest. The load is that of one dumbbell.",
            "Bank mäßig schräg gestellt. Beide Kurzhanteln über die Schultern drücken und seitlich der Brust absenken. Die Last ist die einer Hantel.",
            variantOf = "bench-press",
        ),
        e(
            "push-up", "Push-up", "Liegestütz", BODYWEIGHT_REPS, TOTAL, listOf(CHEST), listOf(TRICEPS, SHOULDERS, CORE), null,
            "Hands under the shoulders, body in one line from head to heels. Lower the chest towards the floor and push back up. Added load is optional; a negative load means support.",
            "Hände unter den Schultern, Körper von Kopf bis Ferse in einer Linie. Die Brust Richtung Boden senken und wieder hochdrücken. Zusatzlast ist möglich; eine negative Last bedeutet Unterstützung.",
        ),
        e(
            "overhead-press", "Overhead press", "Schulterdrücken stehend", WEIGHT_REPS, TOTAL, listOf(SHOULDERS), listOf(TRICEPS, CORE), "barbell",
            "Stand with the bar on the front of the shoulders. Press it straight up until the arms are locked out above the head, then lower it to the shoulders. Keep the trunk tight.",
            "Im Stand, Stange vorne auf den Schultern. Senkrecht nach oben drücken, bis die Arme über dem Kopf gestreckt sind, dann zu den Schultern absenken. Rumpf fest halten.",
        ),
        e(
            "dumbbell-shoulder-press", "Dumbbell shoulder press", "Schulterdrücken mit Kurzhanteln", WEIGHT_REPS, PER_SIDE, listOf(SHOULDERS), listOf(TRICEPS), "dumbbells",
            "Seated or standing, dumbbells at shoulder height. Press them up over the head and lower them again. The load is that of one dumbbell.",
            "Sitzend oder stehend, Kurzhanteln auf Schulterhöhe. Über den Kopf drücken und wieder senken. Die Last ist die einer Hantel.",
            variantOf = "overhead-press",
        ),
        e(
            "lateral-raise", "Lateral raise", "Seitheben", WEIGHT_REPS, PER_SIDE, listOf(SHOULDERS), emptyList(), "dumbbells",
            "Stand with a dumbbell in each hand. Raise the arms out to the sides up to shoulder height with slightly bent elbows and lower them slowly. The load is that of one dumbbell.",
            "Im Stand eine Kurzhantel in jeder Hand. Die Arme mit leicht gebeugten Ellbogen seitlich bis auf Schulterhöhe heben und langsam senken. Die Last ist die einer Hantel.",
        ),
        e(
            "barbell-row", "Barbell row", "Langhantelrudern", WEIGHT_REPS, TOTAL, listOf(BACK), listOf(BICEPS, LOWER_BACK, FOREARMS), "barbell",
            "Hinge forward with a long back, bar hanging below the shoulders. Pull it to the lower ribs, elbows close to the body, and lower it under control.",
            "Mit langem Rücken nach vorne beugen, die Stange hängt unter den Schultern. Zu den unteren Rippen ziehen, Ellbogen nah am Körper, und kontrolliert absenken.",
        ),
        e(
            "one-arm-dumbbell-row", "One-arm dumbbell row", "Einarmiges Kurzhantelrudern", WEIGHT_REPS, PER_SIDE, listOf(BACK), listOf(BICEPS, FOREARMS), "dumbbell, bench",
            "One hand and knee on a bench, the other hand holds the dumbbell. Pull it towards the hip and lower it again. Count repetitions per side.",
            "Eine Hand und ein Knie auf der Bank, die andere Hand hält die Kurzhantel. Zur Hüfte ziehen und wieder senken. Wiederholungen je Seite zählen.",
            variantOf = "barbell-row",
        ),
        e(
            "pull-up", "Pull-up", "Klimmzug", BODYWEIGHT_REPS, TOTAL, listOf(BACK), listOf(BICEPS, FOREARMS), "pull-up bar",
            "Hang from the bar with an overhand grip. Pull until the chin is above the bar and lower yourself until the arms are straight. Added load goes in the load field; a negative load means assistance, e.g. a band.",
            "Im Obergriff an der Stange hängen. Hochziehen, bis das Kinn über der Stange ist, und bis zur Armstreckung absenken. Zusatzgewicht wird als Last eingetragen; eine negative Last bedeutet Unterstützung, z. B. durch ein Band.",
        ),
        e(
            "chin-up", "Chin-up", "Klimmzug im Untergriff", BODYWEIGHT_REPS, TOTAL, listOf(BACK, BICEPS), listOf(FOREARMS), "pull-up bar",
            "Like the pull-up, with palms facing you and hands about shoulder width apart.",
            "Wie der Klimmzug, mit den Handflächen zu dir und etwa schulterbreitem Griff.",
            variantOf = "pull-up",
        ),
        e(
            "inverted-row", "Inverted row", "Rudern am Tisch oder Ring", BODYWEIGHT_REPS, TOTAL, listOf(BACK), listOf(BICEPS, CORE), "low bar or rings",
            "Hang under a low bar with straight body and heels on the floor. Pull the chest to the bar and lower yourself again. The steeper the body, the easier.",
            "Unter einer niedrigen Stange hängen, Körper gestreckt, Fersen am Boden. Die Brust zur Stange ziehen und wieder absenken. Je steiler der Körper, desto leichter.",
        ),
        e(
            "lat-pulldown", "Lat pulldown", "Latzug", WEIGHT_REPS, TOTAL, listOf(BACK), listOf(BICEPS), "cable machine",
            "Sit with the thighs fixed under the pad. Pull the bar down to the upper chest and let it rise until the arms are straight. The load is what the stack shows.",
            "Sitzen, die Oberschenkel unter dem Polster fixiert. Die Stange zur oberen Brust ziehen und zurückführen, bis die Arme gestreckt sind. Die Last ist die Angabe am Gewichtsblock.",
        ),
        e(
            "seated-cable-row", "Seated cable row", "Rudern am Kabelzug", WEIGHT_REPS, TOTAL, listOf(BACK), listOf(BICEPS, FOREARMS), "cable machine",
            "Sit upright, feet against the plate. Pull the handle to the belly, shoulder blades back, and return with straight arms without leaning back and forth.",
            "Aufrecht sitzen, Füße an der Platte. Den Griff zum Bauch ziehen, Schulterblätter nach hinten, und mit gestreckten Armen zurückführen, ohne mit dem Oberkörper zu schwingen.",
        ),
        e(
            "dip", "Dip", "Dip", BODYWEIGHT_REPS, TOTAL, listOf(TRICEPS, CHEST), listOf(SHOULDERS), "parallel bars",
            "Support yourself on straight arms between parallel bars. Lower the body by bending the elbows as far as is comfortable for the shoulders and press back up.",
            "Mit gestreckten Armen zwischen zwei Holmen stützen. Den Körper durch Beugen der Ellbogen so weit absenken, wie es für die Schultern angenehm ist, und wieder hochdrücken.",
        ),
        e(
            "triceps-pushdown", "Triceps pushdown", "Trizepsdrücken am Kabelzug", WEIGHT_REPS, TOTAL, listOf(TRICEPS), emptyList(), "cable machine",
            "Stand at the cable, elbows at your sides. Push the handle down until the arms are straight and let it come back up to about chest height.",
            "Am Kabelzug stehen, Ellbogen am Körper. Den Griff nach unten drücken, bis die Arme gestreckt sind, und bis etwa Brusthöhe zurückkommen lassen.",
        ),
        e(
            "biceps-curl", "Dumbbell curl", "Bizepscurl mit Kurzhanteln", WEIGHT_REPS, PER_SIDE, listOf(BICEPS), listOf(FOREARMS), "dumbbells",
            "Stand with the arms hanging. Bend the elbows and bring the dumbbells to the shoulders without swinging, then lower them. The load is that of one dumbbell.",
            "Im Stand mit hängenden Armen. Die Ellbogen beugen und die Kurzhanteln ohne Schwung zu den Schultern führen, dann senken. Die Last ist die einer Hantel.",
        ),
        e(
            "leg-press", "Leg press", "Beinpresse", WEIGHT_REPS, TOTAL, listOf(QUADRICEPS, GLUTES), listOf(HAMSTRINGS), "leg press machine",
            "Feet about hip width on the platform. Lower it by bending the knees as far as the lower back stays on the seat, then press it away without locking the knees hard.",
            "Füße etwa hüftbreit auf der Platte. Durch Beugen der Knie absenken, so weit der untere Rücken am Polster bleibt, dann wegdrücken, ohne die Knie hart durchzustrecken.",
        ),
        e(
            "walking-lunge", "Walking lunge", "Ausfallschritt gehend", WEIGHT_REPS, PER_SIDE, listOf(QUADRICEPS, GLUTES), listOf(HAMSTRINGS, CORE), "dumbbells",
            "Step forward and lower the back knee towards the floor, then bring the back foot through into the next step. Count steps per leg; the load is that of one dumbbell.",
            "Einen Schritt nach vorne machen und das hintere Knie Richtung Boden senken, dann den hinteren Fuß in den nächsten Schritt durchziehen. Schritte je Bein zählen; die Last ist die einer Hantel.",
        ),
        e(
            "bulgarian-split-squat", "Bulgarian split squat", "Bulgarische Kniebeuge", WEIGHT_REPS, PER_SIDE, listOf(QUADRICEPS, GLUTES), listOf(HAMSTRINGS), "dumbbells, bench",
            "Rear foot on a bench behind you. Lower the back knee towards the floor and push up through the front foot. Count repetitions per leg; the load is that of one dumbbell.",
            "Hinterer Fuß auf einer Bank hinter dir. Das hintere Knie Richtung Boden senken und über den vorderen Fuß hochdrücken. Wiederholungen je Bein zählen; die Last ist die einer Hantel.",
        ),
        e(
            "step-up", "Step-up", "Aufsteiger", WEIGHT_REPS, PER_SIDE, listOf(QUADRICEPS, GLUTES), listOf(CALVES), "box, dumbbells",
            "Put one foot on a box and step up until you stand on it, then step down with control. Count repetitions per leg; the load is that of one dumbbell.",
            "Einen Fuß auf eine Kiste stellen und hinaufsteigen, bis du darauf stehst, dann kontrolliert absteigen. Wiederholungen je Bein zählen; die Last ist die einer Hantel.",
        ),
        e(
            "hip-thrust", "Hip thrust", "Hüftstrecken an der Bank", WEIGHT_REPS, TOTAL, listOf(GLUTES), listOf(HAMSTRINGS), "barbell, bench",
            "Upper back against a bench, bar over the hips, feet flat on the floor. Lift the hips until the body is straight from shoulders to knees and lower them again.",
            "Oberer Rücken an einer Bank, Stange über der Hüfte, Füße flach am Boden. Die Hüfte heben, bis der Körper von den Schultern bis zu den Knien gerade ist, und wieder senken.",
        ),
        e(
            "back-extension", "Back extension", "Rückenstrecken", BODYWEIGHT_REPS, TOTAL, listOf(LOWER_BACK, GLUTES), listOf(HAMSTRINGS), "back extension bench",
            "Hips on the pad, heels fixed. Bend forward from the hips and raise the upper body until it is in line with the legs. Added load is optional.",
            "Hüfte auf dem Polster, Fersen fixiert. Aus der Hüfte nach vorne beugen und den Oberkörper heben, bis er mit den Beinen eine Linie bildet. Zusatzlast ist möglich.",
        ),
        e(
            "calf-raise", "Standing calf raise", "Wadenheben stehend", WEIGHT_REPS, TOTAL, listOf(CALVES), emptyList(), "step, optional weight",
            "Stand with the balls of the feet on a step. Lower the heels below the step and rise onto the toes as high as possible.",
            "Mit den Fußballen auf einer Stufe stehen. Die Fersen unter die Stufe senken und so hoch wie möglich auf die Zehen gehen.",
        ),
        e(
            "kettlebell-swing", "Kettlebell swing", "Kettlebell-Swing", WEIGHT_REPS, TOTAL, listOf(GLUTES, HAMSTRINGS), listOf(LOWER_BACK, CORE, FOREARMS), "kettlebell",
            "Swing the kettlebell back between the legs by pushing the hips back, then drive the hips forward so it floats up to about chest height. The arms only guide it.",
            "Die Kettlebell durch Zurückschieben der Hüfte zwischen die Beine schwingen, dann die Hüfte nach vorne bringen, sodass sie bis etwa Brusthöhe schwebt. Die Arme führen nur.",
        ),
        e(
            "hanging-knee-raise", "Hanging knee raise", "Knieheben im Hang", REPS, TOTAL, listOf(CORE), listOf(FOREARMS), "pull-up bar",
            "Hang from a bar with straight arms. Raise the knees towards the chest without swinging and lower them slowly.",
            "Mit gestreckten Armen an einer Stange hängen. Die Knie ohne Schwung zur Brust heben und langsam senken.",
        ),
        e(
            "plank", "Plank", "Unterarmstütz", TIME, TOTAL, listOf(CORE), listOf(SHOULDERS), null,
            "Support yourself on the forearms and toes, body in one line. Hold the position and breathe normally. The time is the duration of the hold.",
            "Auf Unterarmen und Zehen stützen, Körper in einer Linie. Die Position halten und normal atmen. Die Zeit ist die Haltedauer.",
        ),
        e(
            "side-plank", "Side plank", "Seitstütz", TIME, TOTAL, listOf(CORE), listOf(SHOULDERS), null,
            "Support yourself on one forearm and the side of the feet, hips lifted so the body forms a line. Hold, then switch sides. Enter the time per side.",
            "Auf einem Unterarm und der Fußkante stützen, die Hüfte so heben, dass der Körper eine Linie bildet. Halten, dann die Seite wechseln. Die Zeit je Seite eintragen.",
            variantOf = "plank",
        ),
        e(
            "weighted-plank", "Weighted plank", "Unterarmstütz mit Zusatzlast", WEIGHT_TIME, TOTAL, listOf(CORE), listOf(SHOULDERS), "weight plate",
            "A plank with a plate placed on the upper back by a partner. Enter the load and the duration of the hold.",
            "Ein Unterarmstütz mit einer Scheibe, die eine zweite Person auf den oberen Rücken legt. Last und Haltedauer eintragen.",
            variantOf = "plank",
        ),
        e(
            "dead-hang", "Dead hang", "Passives Hängen", TIME, TOTAL, listOf(FOREARMS), listOf(BACK), "pull-up bar",
            "Hang from a bar with straight arms and relaxed shoulders. The time is how long you hold on.",
            "Mit gestreckten Armen und lockeren Schultern an einer Stange hängen. Die Zeit ist, wie lange du dich hältst.",
        ),
        e(
            "farmers-carry", "Farmer's carry", "Farmer's Walk", DISTANCE_WEIGHT, PER_SIDE, listOf(FOREARMS, CORE), listOf(BACK, GLUTES), "dumbbells or kettlebells",
            "Pick up a weight in each hand and walk upright with short steps. Enter the distance; the load is that of one weight.",
            "In jeder Hand ein Gewicht aufnehmen und aufrecht mit kurzen Schritten gehen. Die Strecke eintragen; die Last ist die eines Gewichts.",
        ),
        e(
            "sled-push", "Sled push", "Schlitten schieben", DISTANCE_WEIGHT, TOTAL, listOf(QUADRICEPS, GLUTES), listOf(CALVES), "sled",
            "Lean into the sled with straight arms and push it with short, powerful steps. The load is the added weight plus the sled if you know it; note which in the exercise note.",
            "Mit gestreckten Armen gegen den Schlitten lehnen und ihn mit kurzen, kräftigen Schritten schieben. Die Last ist das aufgelegte Gewicht, falls bekannt mit Schlitten; welches, steht in der Notiz.",
        ),
        e(
            "rowing-machine", "Rowing machine", "Rudergerät", DISTANCE_TIME, TOTAL, listOf(BACK, QUADRICEPS), listOf(GLUTES, BICEPS), "rowing machine",
            "Push with the legs first, then lean back slightly and pull the handle to the lower ribs; return in reverse order. Enter distance and time from the display.",
            "Zuerst mit den Beinen drücken, dann leicht zurücklehnen und den Griff zu den unteren Rippen ziehen; in umgekehrter Reihenfolge zurück. Strecke und Zeit von der Anzeige eintragen.",
        ),
    )

    val refs: Set<String> = exercises.map { it.ref }.toSet()
}
