package com.lumo.app

object Honest {
    fun reply(low: String, title: String): String? {
        if (Regex("\\b(weather|forecast|news|headlines|scores?|traffic|stocks?|exchange rate)\\b").containsMatchIn(low))
            return "I work offline, $title, so I cannot check the weather, the news or anything online."
        if (Regex("\\b(read|check|any|new|unread)\\b.*\\b(messages?|texts?|sms|whatsapp|emails?|mail)\\b").containsMatchIn(low))
            return "I cannot read your messages yet, $title. That is coming in a later update."
        if (low.contains("where am i") || low.contains("my location"))
            return "I cannot see your location, $title."
        return null
    }
}
