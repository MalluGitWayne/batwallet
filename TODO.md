# To do

Problems found while making Batwallet easier and more reliable, most serious first. `[x]` = fixed, one commit each.

## Problems

- [ ] 1. A half-typed wallet, contact or note is lost when the phone switches to dark mode, changes language or text size, or when you tap beside the form
- [ ] 2. With the app lock on, the result of a backup export or import is never seen: picking the file locks the app, and that closes the Backup sheet
- [ ] 3. One damaged entry in the saved list would crash the app on every start, with no way back
- [ ] 4. The keyboard may learn backup passwords and "correct" addresses and API keys
- [ ] 5. A note on a transaction is lost when you go back without tapping "Save note"
- [ ] 6. Turning on payment alerts after refusing notifications: the switch jumps back without a word
- [ ] 7. "Check before sending" and "Compare" don't understand a whole pasted message; "Check transaction" doesn't understand an explorer link
- [ ] 8. The widget keeps counting a wallet after it is deleted or archived, until the next refresh
- [ ] 9. Very long names push everything else off the wallet's page
- [ ] 10. Renaming a folder to one that exists leaves it twice in the saved folder order
- [ ] 11. Editing a contact says "Edit wallet"

## Easier to use

- [ ] Add a wallet: the copied address is filled in, the name is optional
- [ ] Pasting an address you already saved opens it without asking for the network
- [ ] Forms and choices open as bottom sheets on phones (dialogs on tablets), with the main button within reach
- [ ] Archive, pin and delete have a visible button (they were only behind a long press); so do folder options and selecting several
- [ ] Undo after archiving, moving to a folder and clearing recent checks
- [ ] Save says what is missing instead of only being grey
- [ ] Paste & check says so when nothing usable was copied
- [ ] "Needs payment alerts" leads to the switch
- [ ] Empty Home has an "Add wallet" button
- [ ] The app reopens on Home, Wallets or Contacts, wherever you left it

## Needs your decision (skipped)

## Ideas (not done)

## Feature checklist

Every feature that works in 23.1; checked again after each step.

- Home: total (tap to hide), today's change, received today, months, recent transactions, see all, backup and update lines, deposits on the way
- Check an address: paste, scan with the camera or a photo, share from another app, several addresses in one text, network choice, typo and lookalike warnings, safety check with retry, exchange card, balances per network, other tokens, recent checks
- Tools: check before sending, check transaction, compare addresses
- Wallets and contacts: add, edit, delete, pin, archive, folders (rename, archive, fold, reorder), sort, search, hide small balances, select several, drag to reorder, copy, QR code, share
- History: per network, load more, retry, CSV export, explorer link, follow the money, save as contact, transaction notes
- Settings: theme, language, currency, payment alerts (instant, battery saver, minimum, big payment, quiet hours), daily summary, app lock, backup with or without password, import, payments CSV, API keys, updates and what's new, report a problem
- Outside the app: notifications that open the wallet, home-screen widget, first-run tips
