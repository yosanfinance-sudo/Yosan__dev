# Guided tour narration

The script the voice-over reads in the guided tour (Help > Tour & privacy > Take the tour). The captions show the same words.
The source of truth is `app/src/main/java/com/example/features/walkthrough/GuidedTourScript.kt`; `GuidedTourScriptTest` fails if this file and the code drift apart.

- Voice: the phone's own text-to-speech, Indian English (en-IN) when installed, otherwise another English voice, at media volume, slightly brisk and bright. Nothing is sent off the phone.
- The tour never reads the user's names, balances or records aloud.
- Each stop highlights the part of the screen it talks about (the anchor in brackets). Stops marked *AI only* appear only when the user has added their own AI key (Gemini, Claude or OpenAI).
- Not covered: Excel two-way sync (no button reaches it in this version).

## Statements (9 stops)

1. **Statements** (`tab_statements`)  
   Welcome to Yosan! Let's start right here in Statements, the home of every transaction you import or add. And the best part? Everything stays on your phone.

2. **Import a bank statement** (`import_upload`)  
   Got a bank statement? Drop in a PDF, Excel or CSV file right here. Even password-protected files open on your phone, and Yosan double-checks that the totals add up.

3. **Import history** (`import_history`)  
   The History tab keeps every statement you've imported, with its dates, how many records it had, and the result of that totals check.

4. **Search** (`statements_search`)  
   Looking for something? Search by description, category, reference or amount, and it pops right up.

5. **Filters** (`statements_filters`)  
   Tap Filters to narrow things down by month, account, category, type, or your own date range.

6. **Your records** (`statements_first_record`, or `statements_list` when that isn't shown)  
   Here are your records, newest first. Tap any one to see the details, change its category or add a note.

7. **Change many at once** (`statements_first_record`, or `statements_list` when that isn't shown)  
   Want to change lots at once? Press and hold a record, pick a few more, then set their category or company together, or delete them in one go.

8. **Categories and rules** (`statements_first_record`, or `statements_list` when that isn't shown)  
   Here's the clever part: when you pick a category for a record, Yosan offers to make a rule, so similar ones are filled in for you next time. Borrow and Lend categories keep that money out of your income and spending.

9. **Review from SMS** (`statements_pending`, or `statements_list` when that isn't shown)  
   Turn on Auto tracking and Yosan picks up your bank messages too. New entries wait in a banner up here for your review, and nothing is added until you say yes.

## Dashboard (14 stops)

1. **Dashboard** (`tab_dashboard`)  
   Next up, the Dashboard: your money at a glance! Let's take a quick look around.

2. **Add a record** (`dashboard_add`)  
   Tap plus to add a record by hand: an expense, income, a transfer, money you lend or borrow, an investment or a company expense. You can even just say it with the mic!

3. **Daily spending** (`dashboard_calendar`)  
   The calendar shows what you spent on each day of the month. Great for spotting your busiest days.

4. **Account balances** (`dashboard_balances`)  
   Account balances show every bank account plus your cash in hand, all in one place.

5. **Budget card** (`dashboard_budget_card`)  
   Your budget card shows how much of this month's budget you've used. Tap it to open the planner.

6. **Budget planner** (`budget_summary`)  
   Welcome to the budget planner! Set a limit for each category, copy last month's targets in one tap, and see what's on track.

7. **Categories and monthly breakdown** (`dashboard_categories`, or `tab_dashboard` when that isn't shown)  
   The Categories card ranks where your money goes, with a quick switch between spending and income. The Monthly breakdown card compares one month with the next.

8. **Personal expenses** (`personal_summary`)  
   Personal expenses are your everyday spending, neatly kept apart from work claims, loans and transfers.

9. **Official expenses** (`official_summary`)  
   Official expenses follow each work claim from pending, to applied, to reimbursed, and track company advances too. Set an official keyword in Settings, and matching expenses land here automatically.

10. **Lend** (`lend_summary`)  
   Lend keeps tabs on money you've lent: who owes you, and every repayment as it comes in.

11. **Borrow** (`borrow_summary`)  
   Borrow tracks what you've borrowed and what you've paid back, so you always know what's left to repay.

12. **Investments** (`investments_summary`)  
   Investments gathers what you put into stocks, funds, gold and more, kept separate from your spending.

13. **Rotational and transfers** (`transfers_summary`)  
   Rotational and transfers shows money moving between your own accounts. Don't worry, it never counts as income or spending.

14. **AI assistant** *(AI only)* (`dashboard_ai`)  
   And since you've added your own AI key, tap Ask Yosan AI to ask about your spending, or have it tidy categories and budgets for you after you confirm!

## Reports (4 stops)

1. **Reports** (`tab_reports`)  
   Now for Reports! Build a statement-style report for any period, then save it or share it.

2. **Choose what's in it** (`reports_filters`)  
   Choose what goes in: a month, account, category, type, or a custom date range.

3. **Live preview** (`reports_preview`)  
   The preview updates instantly, so you see exactly what you'll get.

4. **Save and share** (`reports_export`)  
   Happy with it? Save it as a PDF or an Excel file, or share it straight to email or WhatsApp.

## Settings (14 stops)

1. **Settings** (`settings_profile`)  
   Finally, Settings! Up top is your profile card. Tap your name to edit it, or the switch button to change or add an account.

2. **Four tabs** (`settings_tabs`)  
   Settings has four tabs: Finance, Security and data, General, and Help. Let's peek into each one.

3. **Money setup** (`settings_money`)  
   Under Finance, Money setup holds your bank accounts, your categories and rules, and the official expense keyword.

4. **Categories and rules** (`rules_add`)  
   This is Categories and rules. Tap Add to create a category by type: expense, income, investment, lend, borrow or transfer. Every keyword you add becomes a rule.

5. **Try a description** (`rules_tester`)  
   Curious how a record will be filed? Type any description in this box and see which category it gets.

6. **Auto tracking** (`settings_tracking`)  
   Auto tracking reads bank SMS or payment notifications, only if you allow it, and can even scan your inbox for recent transactions.

7. **AI assistant** (`settings_ai`)  
   Have a Gemini, Claude or OpenAI key? Add it here to switch on the AI assistant.

8. **Security and data** (`settings_lock`)  
   Over in Security and data, lock the app with your fingerprint or phone PIN, choose when it locks, and blur amounts until you tap to see them.

9. **Backup and undo** (`settings_backup`)  
   Back up to your own Google Drive with a backup PIN, or save a backup file on your phone. Undo and action history lets you reverse recent changes.

10. **General** (`settings_look`)  
   General is where you make Yosan your own: pick a theme, and set up vibration and notifications.

11. **Dashboard sections** (`settings_dashboard_sections`)  
   Dashboard sections lets you drag cards into the order you like and switch any of them on or off.

12. **Account** (`settings_account`)  
   Need to log out, or delete your account and data? You'll find both right here.

13. **Help** (`settings_help`)  
   Help has this tour with the privacy note, Feedback & bug report, and Check for updates. We'd love to hear from you!

14. **Home screen widget** (no highlight: the widget is on the home screen)  
   One last tip: add the Yosan quick cash widget to your home screen and log a cash spend in seconds. That's the tour. Enjoy Yosan!
