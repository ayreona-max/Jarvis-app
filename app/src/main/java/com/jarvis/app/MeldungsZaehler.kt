package com.jarvis.app

import android.app.Notification
import android.content.Context
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * v0.74: Zaehlt offene Benachrichtigungen je App fuer die Zahlen im Jarvis
 * Launcher. Nur Paketname und Anzahl, im Speicher; Inhalte werden hier nicht
 * gelesen, gespeichert oder verschickt.
 *
 * Warum hier und nicht im Launcher: Google Play Protect blockiert selbst
 * installierte Apps, die den Benachrichtigungszugriff neu anfordern. Diese App
 * hat ihn fuer die WhatsApp-Vorschlaege schon.
 */
object MeldungsZaehler {
    class Eintrag(val app: String, val zaehlt: Boolean, val kopfzeile: Boolean)

    /** Schluessel "paket#nutzernummer" -> Anzahl. */
    @Volatile var zahlen: Map<String, Int> = emptyMap()
        private set

    /** Rein und testbar: Gruppen-Kopfzeilen zaehlen nur, wenn es keine
     *  einzelnen Meldungen dazu gibt. */
    fun zaehle(liste: List<Eintrag>): Map<String, Int> {
        val m = HashMap<String, Int>()
        for (e in liste) if (e.zaehlt && !e.kopfzeile) m[e.app] = (m[e.app] ?: 0) + 1
        for (e in liste) if (e.zaehlt && e.kopfzeile && e.app !in m) m[e.app] = 1
        return m
    }

    /** Nach jeder Aenderung aufrufen (Haupt-Thread). Wirft nie. */
    fun aktualisiere(dienst: NotificationListenerService) {
        try {
            val um = dienst.getSystemService(Context.USER_SERVICE) as UserManager
            val rang = dienst.currentRanking
            val alle: Array<StatusBarNotification> = dienst.activeNotifications ?: return
            setze(zaehle(alle.map { s ->
                val r = NotificationListenerService.Ranking()
                val punkt = rang == null || !rang.getRanking(s.key, r) || r.canShowBadge()
                Eintrag(
                    s.packageName + "#" + um.getSerialNumberForUser(s.user),
                    punkt && s.isClearable,
                    s.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                )
            }))
        } catch (_: Exception) {
        }
    }

    fun leere() = setze(emptyMap())

    private fun setze(neu: Map<String, Int>) {
        if (neu == zahlen) return
        zahlen = neu
        LauncherStand.melde()
    }
}
