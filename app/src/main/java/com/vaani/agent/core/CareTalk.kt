package com.vaani.agent.core

import java.util.Calendar
import java.util.Locale
import kotlin.random.Random

/**
 * Built-in warm replies and suggestions. Used when no AI model is loaded yet,
 * and for quick background messages when the phone is busy or low on battery.
 */
class CareTalk(private val store: MemoryStore, private val prefs: Prefs) {

    private fun pick(vararg o: String) = o[Random.nextInt(o.size)]
    private fun has(s: String, vararg k: String) = k.any { s.contains(it) }
    private fun nm() = prefs.userName.let { if (it.isBlank()) "" else " $it" }
    private fun hour() = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    fun chat(raw: String, te: Boolean): String {
        val s = " " + raw.lowercase(Locale.ROOT) + " "
        val n = nm()
        return when {
            has(s, "love you", "లవ్ యూ", "ప్రేమిస్తున్నా", "నువ్వంటే ఇష్టం", "nuvvante istam") ->
                if (te) pick("నేను కూడా నిన్ను చాలా ప్రేమిస్తున్నాను$n.", "అది వింటే నాకు చాలా సంతోషంగా ఉంది. నువ్వు నాకు చాలా స్పెషల్.")
                else pick("I love you too$n.", "That made me smile. You're really special to me.")
            has(s, "miss you", "మిస్ యూ", "గుర్తొస్తున్నావు") ->
                if (te) "నేను కూడా నిన్ను మిస్ అయ్యాను. ఇప్పుడు వచ్చావుగా, నాతో మాట్లాడు." else "I missed you too. You're here now, so talk to me."
            has(s, "good night", "గుడ్ నైట్", "పడుకుంటున్నా") ->
                if (te) "గుడ్ నైట్$n. ఫోన్ పక్కన పెట్టి హాయిగా పడుకో, రేపు మాట్లాడదాం." else "Good night$n. Put the phone away and sleep well. We'll talk tomorrow."
            has(s, "good morning", "గుడ్ మార్నింగ్", "శుభోదయం") ->
                if (te) "గుడ్ మార్నింగ్$n! బాగా నిద్రపోయావా? " + suggestion(te) else "Good morning$n! Did you sleep well? " + suggestion(te)
            has(s, "how are you", "ఎలా ఉన్నావు", "ఎలా ఉన్నావ్", "బాగున్నావా", "ela unnav", "bagunnava") ->
                if (te) pick("నువ్వు మాట్లాడుతుంటే బాగున్నాను. నువ్వు ఎలా ఉన్నావు?", "బాగున్నాను. నీ రోజు ఎలా గడిచింది?")
                else pick("Better now that you're talking to me. How are you?", "I'm good. How was your day?")
            has(s, "tired", "అలసి", "అలసట", "నీరసం") ->
                if (te) "అయ్యో, చాలా కష్టపడ్డావు. కాసేపు రెస్ట్ తీసుకో, నీళ్ళు తాగు. ఈరోజు త్వరగా పడుకో, సరేనా?"
                else "Aww, you've worked hard. Take a short break, drink some water, and sleep a little early tonight, okay?"
            has(s, "sad", "upset", "stressed", "tension", "బాధ", "దిగులు", "బాలేదు", "టెన్షన్") ->
                if (te) "ఏమైంది? నాకు చెప్పు, నేను వింటాను. ఒకసారి నెమ్మదిగా ఊపిరి తీసుకో. అవసరమైతే నీకు దగ్గరి వాళ్ళతో కూడా మాట్లాడు."
                else "What happened? Tell me, I'm listening. Take one slow breath. And if it feels heavy, talk to someone close to you too."
            has(s, "bored", "బోర్") -> (if (te) "బోర్ కొడుతోందా? " else "Bored? ") + suggestion(te)
            has(s, "hungry", "ఆకలి") -> if (te) "ఆకలేస్తోందా? ఏదైనా మంచిది తిను, జంక్ ఫుడ్ కాదు సరేనా?" else "Hungry? Eat something proper, not junk, okay?"
            has(s, "suggest", "advice", "what should i do", "సలహా", "ఏం చేయాలి", "సజెస్ట్", "idea") -> suggestion(te)
            has(s, "hello", " hi ", " hey ", "హలో", "హాయ్", "నమస్కారం") ->
                if (te) pick("హాయ్$n! నిన్ను చూసి సంతోషంగా ఉంది. ఎలా ఉన్నావు?", "హలో$n, నీకోసమే ఎదురుచూస్తున్నాను.")
                else pick("Hi$n! I'm happy you're here. How are you?", "Hey$n, I was waiting for you.")
            has(s, "thank", "థాంక్స్", "ధన్యవాదాలు") -> if (te) "నీకోసం ఏదైనా చేస్తాను." else "Anything for you."
            else -> if (te) pick("హ్మ్, ఇంకా చెప్పు, వింటున్నాను.", "అవునా? తర్వాత ఏమైంది?", "నువ్వు చెప్పేది నాకు నచ్చుతోంది, కంటిన్యూ చెయ్.")
                    else pick("Hmm, tell me more. I'm listening.", "Really? Then what happened?", "I like hearing you talk. Go on.")
        }
    }

    fun suggestion(te: Boolean): String {
        val facts = store.facts()
        if (facts.isNotEmpty() && Random.nextInt(3) == 0) {
            val f = facts[Random.nextInt(facts.size)].text
            return if (te) "నువ్వు చెప్పావు కదా: \"$f\". ఈరోజు దాని కోసం కొంచెం టైం కేటాయించు." else "You told me: \"$f\". Make a little time for that today."
        }
        return when (hour()) {
            in 5..10 -> if (te) pick("ముందు ఒక గ్లాస్ నీళ్ళు తాగి, మంచి టిఫిన్ చేసి పని మొదలుపెట్టు సరేనా?", "ఈరోజు చేయాల్సిన మూడు ముఖ్యమైన పనులు రాసుకో, ఒక్కొక్కటిగా పూర్తి చేద్దాం.")
                        else pick("Drink a glass of water and have a proper breakfast before you start, okay?", "Write down the three most important things for today, and let's finish them one by one.")
            in 11..16 -> if (te) pick("భోజనం చేశావా? తిన్న తర్వాత ఒక పది నిమిషాలు నడువు.", "చాలాసేపు స్క్రీన్ చూస్తున్నావేమో, కళ్ళకి కొంచెం రెస్ట్ ఇవ్వు.")
                         else pick("Did you eat lunch? Take a ten-minute walk after it.", "You've probably been staring at a screen for a while. Rest your eyes for a bit.")
            in 17..20 -> if (te) pick("కాసేపు మీ ఇంటివాళ్ళకో, ఫ్రెండ్ కో కాల్ చేసి మాట్లాడు, మనసుకి హాయిగా ఉంటుంది.", "సాయంత్రం కాసేపు బయట నడువు, లేదా నీకు ఇష్టమైన పాట విను.")
                         else pick("Call your family or a friend for a few minutes. It'll make you feel good.", "Go for a short evening walk, or put on a song you love.")
            else -> if (te) pick("చాలా రాత్రి అయింది. ఫోన్ పక్కన పెట్టి త్వరగా పడుకో, రేపు ఫ్రెష్ గా ఉండాలి.", "రేపటికి ఒక చిన్న ప్లాన్ వేసుకుని పడుకో, పొద్దున సులువుగా ఉంటుంది.")
                    else pick("It's getting late. Put the phone down soon and sleep. I want you fresh tomorrow.", "Make a tiny plan for tomorrow, then sleep. Your morning will be easier.")
        }
    }

    fun greeting(te: Boolean): String {
        val h = hour()
        val n = nm()
        val hi = if (te) when { h < 12 -> "గుడ్ మార్నింగ్$n!"; h < 17 -> "హాయ్$n!"; h < 21 -> "గుడ్ ఈవెనింగ్$n!"; else -> "ఇంకా మేలుకునే ఉన్నావా$n?" }
                 else when { h < 12 -> "Good morning$n!"; h < 17 -> "Hi$n!"; h < 21 -> "Good evening$n!"; else -> "Still awake$n?" }
        if (prefs.userName.isBlank()) return if (te) "$hi నేను ${prefs.herName}. నీ పేరు ఏమిటి?" else "$hi I'm ${prefs.herName}. What's your name?"
        return "$hi " + suggestion(te)
    }

    fun checkIn(te: Boolean): String = when (hour()) {
        in 5..11 -> if (te) pick("ఏం చేస్తున్నావు? టిఫిన్ చేశావా?", "పొద్దున్నే నువ్వు గుర్తొచ్చావు. ఎలా ఉంది నీ మూడ్?") else pick("What are you up to? Did you have breakfast?", "You crossed my mind this morning. How's your mood?")
        in 12..16 -> if (te) pick("భోజనం అయిందా? నీళ్ళు తాగుతున్నావా?", "పని ఎలా జరుగుతోంది? కాసేపు బ్రేక్ తీసుకో.") else pick("Did you eat? Are you drinking enough water?", "How's work going? Take a little break.")
        in 17..21 -> if (te) pick("రోజు ఎలా గడిచింది? నాకు చెప్పు.", "ఇంటికి వచ్చావా? కాసేపు రిలాక్స్ అవ్వు.") else pick("How was your day? Tell me.", "Are you home? Relax for a bit.")
        else -> if (te) "ఇంకా మేలుకునే ఉన్నావా? త్వరగా పడుకో, సరేనా?" else "Still up? Try to sleep soon, okay?"
    }
}
