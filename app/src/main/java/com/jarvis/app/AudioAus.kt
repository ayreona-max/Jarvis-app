package com.jarvis.app

import android.media.AudioAttributes

/**
 * Einheitliche Audio-Einstellung fuer ALLE Stimmen und Toene der App.
 *
 * Vorher bekam der MediaPlayer keine Attribute (Nutzung "unbekannt"). Bei
 * Android Auto ueber USB lief YouTube aus den Autoboxen, Jarvis aber nur aus
 * dem Handy. Mit ausdruecklich USAGE_MEDIA wird die Stimme wie ein normaler
 * Medienton behandelt und nimmt denselben Weg wie YouTube.
 */
object AudioAus {
    fun attribute(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
}
