package com.example.features.walkthrough

/** The four parts of the guided tour, in the order it walks through them. */
enum class TourSection(val label: String, val tabAnchor: String) {
    STATEMENTS("Statements", "tab_statements"),
    DASHBOARD("Dashboard", "tab_dashboard"),
    REPORTS("Reports", "tab_reports"),
    SETTINGS("Settings", "tab_settings")
}

/** Which screen the app shows while a stop is narrated. */
enum class TourScreen {
    STATEMENTS, IMPORT, IMPORT_HISTORY,
    DASHBOARD, BUDGET, PERSONAL_EXPENSES, OFFICIAL_EXPENSES, LEND, BORROW, INVESTMENTS, TRANSFERS,
    REPORTS,
    SETTINGS_FINANCE, CATEGORIES_RULES, SETTINGS_SECURITY, SETTINGS_GENERAL, SETTINGS_HELP
}

/**
 * One stop of the guided tour: [narration] is both spoken and shown as the caption, so the two
 * always match. [anchor] is the [tourAnchor] id of the part of the screen it highlights;
 * [fallbackAnchor] is highlighted instead when that part isn't there (for example, no records yet).
 * Only the closing widget tip has no anchor: the widget lives on the home screen, not in the app.
 */
data class TourStop(
    val id: String,
    val section: TourSection,
    val title: String,
    val narration: String,
    val screen: TourScreen,
    val anchor: String?,
    val fallbackAnchor: String? = null,
    val requiresAi: Boolean = false
)

/**
 * The narrated tour script. Every section starts with an overview, then its parts. It describes
 * features only: never the user's own names, balances or records. Edit the text here (and keep
 * docs/tour-narration.md in step: a unit test checks it).
 *
 * Not covered on purpose: Excel two-way sync (no button reaches it in this version).
 */
object GuidedTourScript {

    val stops: List<TourStop> = listOf(
        // ---- Statements ----
        TourStop(
            "statements_overview", TourSection.STATEMENTS, "Statements",
            "Welcome to Yosan! Let's start right here in Statements, the home of every transaction you import or add. And the best part? Everything stays on your phone.",
            TourScreen.STATEMENTS, anchor = "tab_statements"
        ),
        TourStop(
            "statements_import", TourSection.STATEMENTS, "Import a bank statement",
            "Got a bank statement? Drop in a PDF, Excel or CSV file right here. Even password-protected files open on your phone, and Yosan double-checks that the totals add up.",
            TourScreen.IMPORT, anchor = "import_upload"
        ),
        TourStop(
            "statements_history", TourSection.STATEMENTS, "Import history",
            "The History tab keeps every statement you've imported, with its dates, how many records it had, and the result of that totals check.",
            TourScreen.IMPORT_HISTORY, anchor = "import_history"
        ),
        TourStop(
            "statements_search", TourSection.STATEMENTS, "Search",
            "Looking for something? Search by description, category, reference or amount, and it pops right up.",
            TourScreen.STATEMENTS, anchor = "statements_search"
        ),
        TourStop(
            "statements_filters", TourSection.STATEMENTS, "Filters",
            "Tap Filters to narrow things down by month, account, category, type, or your own date range.",
            TourScreen.STATEMENTS, anchor = "statements_filters"
        ),
        TourStop(
            "statements_records", TourSection.STATEMENTS, "Your records",
            "Here are your records, newest first. Tap any one to see the details, change its category or add a note.",
            TourScreen.STATEMENTS, anchor = "statements_first_record", fallbackAnchor = "statements_list"
        ),
        TourStop(
            "statements_bulk", TourSection.STATEMENTS, "Change many at once",
            "Want to change lots at once? Press and hold a record, pick a few more, then set their category or company together, or delete them in one go.",
            TourScreen.STATEMENTS, anchor = "statements_first_record", fallbackAnchor = "statements_list"
        ),
        TourStop(
            "statements_categorise", TourSection.STATEMENTS, "Categories and rules",
            "Here's the clever part: when you pick a category for a record, Yosan offers to make a rule, so similar ones are filled in for you next time. Borrow and Lend categories keep that money out of your income and spending.",
            TourScreen.STATEMENTS, anchor = "statements_first_record", fallbackAnchor = "statements_list"
        ),
        TourStop(
            "statements_sms", TourSection.STATEMENTS, "Review from SMS",
            "Turn on Auto tracking and Yosan picks up your bank messages too. New entries wait in a banner up here for your review, and nothing is added until you say yes.",
            TourScreen.STATEMENTS, anchor = "statements_pending", fallbackAnchor = "statements_list"
        ),

        // ---- Dashboard ----
        TourStop(
            "dashboard_overview", TourSection.DASHBOARD, "Dashboard",
            "Next up, the Dashboard: your money at a glance! Let's take a quick look around.",
            TourScreen.DASHBOARD, anchor = "tab_dashboard"
        ),
        TourStop(
            "dashboard_add", TourSection.DASHBOARD, "Add a record",
            "Tap plus to add a record by hand: an expense, income, a transfer, money you lend or borrow, an investment or a company expense. You can even just say it with the mic!",
            TourScreen.DASHBOARD, anchor = "dashboard_add"
        ),
        TourStop(
            "dashboard_calendar", TourSection.DASHBOARD, "Daily spending",
            "The calendar shows what you spent on each day of the month. Great for spotting your busiest days.",
            TourScreen.DASHBOARD, anchor = "dashboard_calendar"
        ),
        TourStop(
            "dashboard_balances", TourSection.DASHBOARD, "Account balances",
            "Account balances show every bank account plus your cash in hand, all in one place.",
            TourScreen.DASHBOARD, anchor = "dashboard_balances"
        ),
        TourStop(
            "dashboard_budget_card", TourSection.DASHBOARD, "Budget card",
            "Your budget card shows how much of this month's budget you've used. Tap it to open the planner.",
            TourScreen.DASHBOARD, anchor = "dashboard_budget_card"
        ),
        TourStop(
            "dashboard_budget", TourSection.DASHBOARD, "Budget planner",
            "Welcome to the budget planner! Set a limit for each category, copy last month's targets in one tap, and see what's on track.",
            TourScreen.BUDGET, anchor = "budget_summary"
        ),
        TourStop(
            "dashboard_categories", TourSection.DASHBOARD, "Categories and monthly breakdown",
            "The Categories card ranks where your money goes, with a quick switch between spending and income. The Monthly breakdown card compares one month with the next.",
            TourScreen.DASHBOARD, anchor = "dashboard_categories", fallbackAnchor = "tab_dashboard"
        ),
        TourStop(
            "dashboard_personal", TourSection.DASHBOARD, "Personal expenses",
            "Personal expenses are your everyday spending, neatly kept apart from work claims, loans and transfers.",
            TourScreen.PERSONAL_EXPENSES, anchor = "personal_summary"
        ),
        TourStop(
            "dashboard_official", TourSection.DASHBOARD, "Official expenses",
            "Official expenses follow each work claim from pending, to applied, to reimbursed, and track company advances too. Set an official keyword in Settings, and matching expenses land here automatically.",
            TourScreen.OFFICIAL_EXPENSES, anchor = "official_summary"
        ),
        TourStop(
            "dashboard_lend", TourSection.DASHBOARD, "Lend",
            "Lend keeps tabs on money you've lent: who owes you, and every repayment as it comes in.",
            TourScreen.LEND, anchor = "lend_summary"
        ),
        TourStop(
            "dashboard_borrow", TourSection.DASHBOARD, "Borrow",
            "Borrow tracks what you've borrowed and what you've paid back, so you always know what's left to repay.",
            TourScreen.BORROW, anchor = "borrow_summary"
        ),
        TourStop(
            "dashboard_investments", TourSection.DASHBOARD, "Investments",
            "Investments gathers what you put into stocks, funds, gold and more, kept separate from your spending.",
            TourScreen.INVESTMENTS, anchor = "investments_summary"
        ),
        TourStop(
            "dashboard_transfers", TourSection.DASHBOARD, "Rotational and transfers",
            "Rotational and transfers shows money moving between your own accounts. Don't worry, it never counts as income or spending.",
            TourScreen.TRANSFERS, anchor = "transfers_summary"
        ),
        TourStop(
            "dashboard_ai", TourSection.DASHBOARD, "AI assistant",
            "And since you've added your own AI key, tap Ask Yosan AI to ask about your spending, or have it tidy categories and budgets for you after you confirm!",
            TourScreen.DASHBOARD, anchor = "dashboard_ai", requiresAi = true
        ),

        // ---- Reports ----
        TourStop(
            "reports_overview", TourSection.REPORTS, "Reports",
            "Now for Reports! Build a statement-style report for any period, then save it or share it.",
            TourScreen.REPORTS, anchor = "tab_reports"
        ),
        TourStop(
            "reports_filters", TourSection.REPORTS, "Choose what's in it",
            "Choose what goes in: a month, account, category, type, or a custom date range.",
            TourScreen.REPORTS, anchor = "reports_filters"
        ),
        TourStop(
            "reports_preview", TourSection.REPORTS, "Live preview",
            "The preview updates instantly, so you see exactly what you'll get.",
            TourScreen.REPORTS, anchor = "reports_preview"
        ),
        TourStop(
            "reports_export", TourSection.REPORTS, "Save and share",
            "Happy with it? Save it as a PDF or an Excel file, or share it straight to email or WhatsApp.",
            TourScreen.REPORTS, anchor = "reports_export"
        ),

        // ---- Settings ----
        TourStop(
            "settings_overview", TourSection.SETTINGS, "Settings",
            "Finally, Settings! Up top is your profile card. Tap your name to edit it, or the switch button to change or add an account.",
            TourScreen.SETTINGS_FINANCE, anchor = "settings_profile"
        ),
        TourStop(
            "settings_tabs", TourSection.SETTINGS, "Four tabs",
            "Settings has four tabs: Finance, Security and data, General, and Help. Let's peek into each one.",
            TourScreen.SETTINGS_FINANCE, anchor = "settings_tabs"
        ),
        TourStop(
            "settings_money", TourSection.SETTINGS, "Money setup",
            "Under Finance, Money setup holds your bank accounts, your categories and rules, and the official expense keyword.",
            TourScreen.SETTINGS_FINANCE, anchor = "settings_money"
        ),
        TourStop(
            "settings_rules", TourSection.SETTINGS, "Categories and rules",
            "This is Categories and rules. Tap Add to create a category by type: expense, income, investment, lend, borrow or transfer. Every keyword you add becomes a rule.",
            TourScreen.CATEGORIES_RULES, anchor = "rules_add"
        ),
        TourStop(
            "settings_rules_tester", TourSection.SETTINGS, "Try a description",
            "Curious how a record will be filed? Type any description in this box and see which category it gets.",
            TourScreen.CATEGORIES_RULES, anchor = "rules_tester"
        ),
        TourStop(
            "settings_tracking", TourSection.SETTINGS, "Auto tracking",
            "Auto tracking reads bank SMS or payment notifications, only if you allow it, and can even scan your inbox for recent transactions.",
            TourScreen.SETTINGS_FINANCE, anchor = "settings_tracking"
        ),
        TourStop(
            "settings_ai", TourSection.SETTINGS, "AI assistant",
            "Have a Gemini, Claude or OpenAI key? Add it here to switch on the AI assistant.",
            TourScreen.SETTINGS_FINANCE, anchor = "settings_ai"
        ),
        TourStop(
            "settings_security", TourSection.SETTINGS, "Security and data",
            "Over in Security and data, lock the app with your fingerprint or phone PIN, choose when it locks, and blur amounts until you tap to see them.",
            TourScreen.SETTINGS_SECURITY, anchor = "settings_lock"
        ),
        TourStop(
            "settings_backup", TourSection.SETTINGS, "Backup and undo",
            "Back up to your own Google Drive with a backup PIN, or save a backup file on your phone. Undo and action history lets you reverse recent changes.",
            TourScreen.SETTINGS_SECURITY, anchor = "settings_backup"
        ),
        TourStop(
            "settings_general", TourSection.SETTINGS, "General",
            "General is where you make Yosan your own: pick a theme, and set up vibration and notifications.",
            TourScreen.SETTINGS_GENERAL, anchor = "settings_look"
        ),
        TourStop(
            "settings_dashboard_sections", TourSection.SETTINGS, "Dashboard sections",
            "Dashboard sections lets you drag cards into the order you like and switch any of them on or off.",
            TourScreen.SETTINGS_GENERAL, anchor = "settings_dashboard_sections"
        ),
        TourStop(
            "settings_account", TourSection.SETTINGS, "Account",
            "Need to log out, or delete your account and data? You'll find both right here.",
            TourScreen.SETTINGS_GENERAL, anchor = "settings_account"
        ),
        TourStop(
            "settings_help", TourSection.SETTINGS, "Help",
            "Help has this tour with the privacy note, Feedback & bug report, and Check for updates. We'd love to hear from you!",
            TourScreen.SETTINGS_HELP, anchor = "settings_help"
        ),
        TourStop(
            "settings_widget", TourSection.SETTINGS, "Home screen widget",
            "One last tip: add the Yosan quick cash widget to your home screen and log a cash spend in seconds. That's the tour. Enjoy Yosan!",
            TourScreen.SETTINGS_HELP, anchor = null
        )
    )

    /** The stops for this user: AI stops only when they have their own AI key. */
    fun stopsFor(aiEnabled: Boolean): List<TourStop> = stops.filter { aiEnabled || !it.requiresAi }
}
