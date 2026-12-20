package com.example.presentation.navigation

object NavTabs {
    val CHOOSABLE_ROUTES = listOf("fitness", "nutrition", "sleep", "health", "mind_body", "cycle", "friends", "settings")

    /** The Cycle tab exists only for profiles that can use the cycle tracker (Female); everyone else never sees or keeps it. */
    fun chooseable(cycleAllowed: Boolean): List<String> =
        if (cycleAllowed) CHOOSABLE_ROUTES else CHOOSABLE_ROUTES.filter { it != "cycle" }
    val DEFAULT_BAR = listOf("fitness", "nutrition", "health")
    const val MAX_BAR = 3

    /** Screens that show the greeting top bar (the dashboard-style tabs). */
    val TOP_BAR_ROUTES = setOf("today", "fitness", "nutrition", "sleep", "health", "mind_body")

    /** True for Today and every chooseable tab: the bottom bar is visible on these routes. */
    fun isTabRoute(route: String?): Boolean {
        return route != null && (route == "today" || route in CHOOSABLE_ROUTES)
    }

    /**
     * Where the floating assistant button is shown. Never before login (auth, onboarding, consent), never where it would cover something the person
     * has to tap (the chat input, the exercise library's bottom action bar, the scanner, forms the app opens full screen) and never on the assistant itself.
     */
    private val NO_ASSISTANT_BUTTON = setOf(
        "auth", "onboarding", "privacy_consent", "privacy_policy", "terms_of_service",
        "exercise_library", "foodlog", "scanner", "cycle", "cycle_settings", "universal_assistant"
    )

    /** Screens a notification (or any other app that starts MainActivity) may open through the NAVIGATE_TO extra: the ones our own notifications use. */
    private val NOTIFICATION_ROUTES = setOf(
        "today", "fitness", "nutrition", "health", "sleep", "settings", "friends", "scanner", "cycle",
        "weightlog", "glucoselog", "mindfulness_timer", "medicine_history", "leaderboard", "badges"
    )
    private val DM_ROUTE = Regex("""^dm/[A-Za-z0-9_-]{1,100}/[^/]{0,80}$""")

    fun dmRoute(pairId: String, friendName: String): String {
        val rawEncoded = java.net.URLEncoder.encode(friendName, "UTF-8").replace("+", "%20")
        var truncated = if (rawEncoded.length <= 80) rawEncoded else rawEncoded.take(80)
        // Avoid leaving an incomplete %XX escape sequence at the end after truncation
        val pctIndex = truncated.lastIndexOf('%')
        if (pctIndex >= truncated.length - 2 && pctIndex >= 0) {
            truncated = truncated.substring(0, pctIndex)
        }
        return "dm/$pairId/$truncated"
    }

    fun isAllowedNotificationRoute(route: String?): Boolean =
        route != null && (route in NOTIFICATION_ROUTES || DM_ROUTE.matches(route))

    fun showsAssistantButton(route: String?): Boolean {
        if (route == null) return false
        if (route.startsWith("dm/") || route.startsWith("universal_assistant")) return false
        return route !in NO_ASSISTANT_BUTTON
    }

    fun showsTopBar(route: String?): Boolean {
        return route != null && route in TOP_BAR_ROUTES
    }

    fun parse(csv: String?, cycleAllowed: Boolean = false): List<String> {
        if (csv.isNullOrBlank()) return DEFAULT_BAR
        val allowed = chooseable(cycleAllowed)
        val routes = csv.split(",")
            .map { it.trim().lowercase() }
            .filter { it in allowed }
            .distinct()
            .take(MAX_BAR)
        return if (routes.isEmpty()) DEFAULT_BAR else routes
    }

    fun toCsv(routes: List<String>): String {
        return routes.joinToString(",")
    }

    fun hidden(bar: List<String>, cycleAllowed: Boolean = false): List<String> {
        return chooseable(cycleAllowed).filter { it !in bar }
    }

    fun toggle(bar: List<String>, route: String): List<String> {
        if (route !in CHOOSABLE_ROUTES) return bar
        return if (route in bar) {
            if (bar.size > 1) {
                bar.filter { it != route }
            } else {
                bar
            }
        } else {
            if (bar.size < MAX_BAR) {
                bar + route
            } else {
                bar
            }
        }
    }

    fun moveUp(bar: List<String>, route: String): List<String> {
        val index = bar.indexOf(route)
        if (index <= 0) return bar
        val newList = bar.toMutableList()
        val temp = newList[index]
        newList[index] = newList[index - 1]
        newList[index - 1] = temp
        return newList
    }

    fun moveDown(bar: List<String>, route: String): List<String> {
        val index = bar.indexOf(route)
        if (index < 0 || index >= bar.size - 1) return bar
        val newList = bar.toMutableList()
        val temp = newList[index]
        newList[index] = newList[index + 1]
        newList[index + 1] = temp
        return newList
    }
}
