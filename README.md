# Batwallet

A minimalist, **read-only** Android crypto wallet viewer. Paste, share or scan any wallet address and it
detects the network, shows balances (USDT-focused), history and safety checks. It never asks for
private keys and can't move funds.

Made by MalluWayne with Claude.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/home-dark.png" width="230" alt="Home in black (OLED) theme"><br><sub>Home (black theme)</sub></td>
    <td align="center"><img src="docs/screenshots/wallets.png" width="230" alt="Wallets tab with folders"><br><sub>Wallets & folders</sub></td>
    <td align="center"><img src="docs/screenshots/wallet.png" width="230" alt="A wallet with balances and safety check"><br><sub>Wallet + safety check</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/history.png" width="230" alt="Transaction history"><br><sub>History</sub></td>
    <td align="center"><img src="docs/screenshots/transaction.png" width="230" alt="Transaction details"><br><sub>Transaction details</sub></td>
    <td align="center"><img src="docs/screenshots/tools.png" width="230" alt="Recently checked and tools"><br><sub>Recent checks & tools</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/home.png" width="230" alt="Home in white theme"><br><sub>Home (white theme)</sub></td>
    <td align="center"><img src="docs/screenshots/wallets-dark.png" width="230" alt="Wallets in black theme"><br><sub>Wallets (black theme)</sub></td>
    <td align="center"><img src="docs/screenshots/settings.png" width="230" alt="Settings"><br><sub>Settings</sub></td>
  </tr>
</table>

<sub>Screenshots use public exchange addresses as examples, which is why the totals are so large - im poor .</sub>

## Features

### Check any address
- **~30 networks**: Tron (TRC20), BSC (BEP20), Ethereum (ERC20), Polygon, Arbitrum, Optimism, Base, Avalanche, Celo, Sonic, Ethereum Classic, VeChain, TON, Aptos, Solana, Bitcoin, Bitcoin Cash, Litecoin, Dogecoin, XRP, Cardano, Polkadot, Cosmos, Stellar, Algorand, NEAR, Tezos, EOS
- **Detects the network** from the address; for a 0x address you pick BSC, Ethereum, … (or all)
- **Smart paste**: copy a whole chat message and Batwallet finds the address in it. Words like "BEP20" or "ERC20" pick the network for you
- **Share → Batwallet** from Telegram, a browser or any app
- **QR codes** with the camera, or from a saved photo or screenshot
- **Safety check** before you send: scam databases (GoPlus), Tether freeze list, smart contracts, new or unused addresses, known exchange wallets
- **Lookalike warning**: flags addresses made to look like yours (address poisoning) and hides dust transfers used for it

### Your wallets
- **Saved wallets and contacts** with folders (e.g. Binance, Trust Wallet), notes and pinning
- **Drag to reorder**, sort by value or name, search, archive, select several to move or delete
- **Duplicate check** so the same address isn't saved twice
- **Balances in USDT** by default, or in $, ₹, €, £, AED, ₼ or ₽, with today's change
- **Low-gas warning** when one of your own wallets holds USDT but not enough TRX / BNB / ETH to send it (not shown for exchange wallets, which pay their own fees)

### History & transactions
- **Transfers per network** with the other side named (your wallets, contacts, known exchanges) and friendly dates
- **Follow the money**: tap any address in a transaction to open it
- **Check a transaction ID** on EVM chains, Tron, Aptos, TON, Bitcoin, Litecoin or Solana: amount, from, to and status
- **Compare two addresses** character by character
- **Typos caught**: addresses are checked against their built-in checksum before you save or send
- **Export history** as CSV, or open it in the blockchain explorer; export **all wallets' payments** as one CSV
- **Notes** on transactions ("rent for May"), kept in backups

### Alerts
- **Instant** (every 30 s) or **battery saver** (every 15 min, and every 30 s while charging)
- **Minimum amount** and **big-payment** alerts (louder, longer vibration)
- **Daily summary** at 9 AM: your total, today's change and yesterday's payments in and out
- **Quiet hours** (alerts arrive silently, big payments still ring) and per-wallet **Silent** or **Muted** alerts
- Tap an alert to open that wallet; amounts stay off the lock screen when balances are hidden or the app lock is on
- **Received today** on Home, and a **month-by-month** in/out summary
- **Home-screen widget** with your total and today's payments
- **Works sideways and on tablets**, in light and dark, with large text
- Notifications name the wallet (folder · name), never the address

### Privacy & security
- **Read-only**: no private keys, no seed phrases, can't move funds
- **Fingerprint lock** (or phone PIN) with auto-lock time and lock on screen off
- **Hide balances** with a tap; showing them again asks for your fingerprint
- **Backups** of wallets, folders, notes and settings to a file, optionally protected with a password (AES-256-GCM); API keys are only included with a password
- No account, no server, no ads, no tracking

### Look & feel
- Four themes: System, Dark, OLED (black) and Light; one gold accent
- Real logos for coins, networks and exchanges
- English, Русский and हिन्दी
- Swipe between Home, Wallets and Settings; short tips the first time you open each tab

## How to use

1. Install the APK and open Batwallet.
2. Copy a wallet address (or a whole message containing one) and tap **Paste & check**, or tap **Scan**.
3. Tap **Save** on the result to add it to your wallets. Or copy the address and tap **+** on the Wallets tab: it is filled in, and the name is optional.
4. **⋯** next to Paste & check has recent checks, check before sending, transaction lookup and address compare.
5. Turn on **Settings → Notifications → Payment alerts** to hear about payments.

Pin, archive and delete are under **⋯** on a wallet's page. Folders have their own **⋯**, and **⋯** at the top of Wallets sorts
or selects several. Archiving, moving to a folder and clearing recent checks can be undone for a few seconds.

## Backup and restore

- **Back up:** Settings → Backup → Export, choose a password (or leave it empty) and where to save the file. Keep a copy
  somewhere other than the phone. Without the password a protected backup can't be opened by anyone.
- **Restore:** install Batwallet, then Settings → Backup → Import and pick the file. It only adds what is missing: wallets you
  already have stay as they are, so importing twice does no harm.
- The app reminds you on Home when there's no backup, or when the last one is over 30 days old. Android's own phone backup
  (if it's on) also includes your wallets.

## Common problems

| Problem | What to do |
|---|---|
| "Too many requests" or "check failed" | The free services limit how often you can ask. Wait a minute and tap Retry. A free TronGrid or Etherscan key (Settings) helps |
| No payment alerts | Settings → Notifications: turn them on and allow notifications. If they come late, use Instant and allow Batwallet to run without battery limits |
| "App not installed" on updating | The APK is signed with another key (e.g. a debug build). Export a backup, uninstall, install the new APK, import |
| Forgot the backup password | That file can't be opened. Export a new backup from the phone that still has the wallets |
| The app closed by itself | Settings → Report a problem has the last crash report; it holds no addresses |
| The build stops at signing | Set the release key (see Build), or add `-PallowDebugSigning=true` for a test build |

## Download

Get the APK from the [Releases](../../releases) page and install it on Android 9 or newer.

### Not seeing updates?

Batwallet looks for new versions by itself (Settings → Updates). Versions **21.3 and older** look in a place that
no longer exists, so they never find one. Install the latest APK by hand once from
https://github.com/MalluGitWayne/batwallet/releases (it installs over the old one and keeps your wallets); after
that, updates show up in the app again.

## Privacy

There's no account and no server. Wallets and settings stay on the phone. The app only asks public
blockchain services (and price feeds) about the addresses you look up.

## Run and build

To try a change: open the folder in Android Studio and press Run, or `gradlew.bat installDebug` with a phone or emulator connected.
Tests: `gradlew.bat testDebugUnitTest`.

1. Install Android Studio (or the Android SDK) and JDK 21 (the code targets Java 17; any JDK 17 or newer builds it).
2. Create `local.properties` in this folder with your SDK path, e.g.
   `sdk.dir=C\:\\Users\\YOU\\AppData\\Local\\Android\\Sdk` (Windows) or `sdk.dir=/home/you/Android/Sdk`.
3. Build: `./gradlew assembleRelease` (Windows: `gradlew.bat assembleRelease`).
   The APK lands in `app/build/outputs/apk/release/`.
   Release builds use R8 (minify + shrink). They are signed with your release key when `BATWALLET_STORE_FILE`
   (and its password and alias) are set in `~/.gradle/gradle.properties`; without those the release build stops
   with an error. To build anyway, add `-PallowDebugSigning=true` (e.g. `gradlew.bat assembleRelease -PallowDebugSigning=true`):
   the APK is then signed with the **debug** key, which can't update an install signed with another key (uninstall
   first, after exporting a backup).
   Never commit a signing key: `*.jks` / `*.keystore` are in `.gitignore`.

## Release a new version

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. `gradlew.bat testDebugUnitTest assembleRelease` (needs the release key; keep a copy of that key somewhere safe: without it
   nobody can update the app they have installed).
3. Merge to `main`, then create a GitHub release with the tag `vX.Y` and attach the APK as `Batwallet.apk`. The repository must
   stay public: the app looks for updates there.

`applicationId` is `com.malluwayne.batwallet`; the Kotlin package / namespace is still `com.example.walletlookup`.

## Source map (`app/src/main/java/com/example/walletlookup/`)

| File | What it does |
|---|---|
| `Theme.kt` | The one place for the look: colours (one gold accent; red and orange only for warnings), six text sizes, spacing, corners, themes (System / Dark / OLED / Light), and shared pieces (main button, notices, tiles) |
| `MainActivity.kt` | Fingerprint lock, `App()` state shared by the tabs, bottom bar and swiping, first-run tips |
| `HomeTab.kt` | Home: total, recent payments, the page of the address being looked at, monthly summary |
| `WalletsTab.kt` | Saved wallets and contacts: folders, search, sorting, drag-to-reorder |
| `SettingsTab.kt` | Settings and the rows it is made of (switch, radio, chips) |
| `Sheets.kt` | The one form and choice window: a sheet from the bottom on phones, a dialog on tablets; delete question, keyboards, longest lengths |
| `WalletDialogs.kt` | Save / edit a wallet, QR code, network picker |
| `RecentPayments.kt` | Merging history and alerts into Home's list of recent payments |
| `Totals.kt` | Sums that count each account and network once: totals and payment summaries |
| `AddressCheck.kt` | Address checksums (Base58Check, bech32, CashAddr, EIP-55, Stellar, TON): catches typos |
| `Lookup.kt` | Address detection (~30 networks), smart-paste extraction, balance lookups, prices (CoinMarketCap → Binance → Bybit → CoinGecko), currencies (`Fiat`), formatting, explorer links, `http()` |
| `Insights.kt` | Transaction history per network, safety checks (GoPlus, Tether freeze, contract, activity), cached log-scan history for Polygon / Arbitrum / Base / Sonic (and BSC's fallback) |
| `Extras.kt` | History for BTC, LTC, BCH, DOGE, XRP, Stellar, Algorand, Tezos, Solana; native-coin transfers; BSC stablecoin transfers (Binplorer); other tokens |
| `InsightsUi.kt` | History screen, transaction detail screen, safety card |
| `HomeExtras.kt` | Home sections: recent transactions, activity, recently checked, other tokens |
| `TxLookup.kt` | Find a transaction by its ID (EVM chains, Tron, Aptos, TON, Bitcoin, Litecoin, Solana) |
| `Tools.kt` | Address chooser, check before sending, check transaction, compare addresses |
| `Alerts.kt` | Payment alerts: WorkManager (15 min), charging job (30 s), foreground `WatchService` (instant, 30 s), daily summary, big-payment and low-gas alerts |
| `Store.kt` | SharedPreferences store: saved wallets (`SavedAddress`), caches, settings, backup export/import, name labels |
| `BackupCrypto.kt` | Password-protected backups (PBKDF2 + AES-256-GCM) |
| `Platforms.kt` | Known exchange hot wallets (Binance, Bybit, OKX, …) and exchange-wallet detection |
| `ExchangeUi.kt` | Exchange logos and the exchange card on an address |
| `Updates.kt`, `SelfUpdate.kt`, `UpdateUi.kt` | Daily update check against GitHub Releases, in-app download and install, "What's new" |
| `SolanaTokens.kt`, `Loading.kt` | Solana token accounts; loading indicators |
| `TotalWidget.kt` | Home-screen widget: your total and what came in today (dots when balances are hidden or the app lock is on) |
| `Share.kt` | Share text + branded QR card image, CSV export |
| `Scanner.kt` | QR scanner (camera and imported photo), crisp square QR generation |
| `Logos.kt` | Coin / network logos, in/out colours |
| `I18n.kt` | Languages (English / Russian / Hindi) via `res/raw/i18n.tsv`, first-run tips |
| `BatText.kt` | App-wide `Text()` wrapper that translates every label (screens don't import material3 `Text`) |
| `BatApp.kt` | Crash handler that saves the last crash report |

Resources: `res/drawable-nodpi/coin_*.png` (CC0 cryptocurrency-icons), `res/drawable/coin_ton.xml` and `coin_apt.xml`,
`res/raw/i18n.tsv` (tab-separated: English, Russian, Hindi).

## Conventions and gotchas

- Addresses can carry a network tag: `0xabc…@BSC`. Use `rawAddress()`, `netOf()`, `withNet()`, `labelOf()`.
- Adding a UI string: write it in English inside `Text("…")`, then add a line to `res/raw/i18n.tsv`.
- R8 is on: `proguard-rules.pro` keeps Room/WorkManager classes. Removing those rules makes the app crash on launch.
- Solana's public RPC rejects batched requests — keep those calls unbatched.
- Etherscan's free API key no longer covers BSC, Polygon, Arbitrum or Base. BSC asks Binplorer first (`bscStableTransfers`, free key, latest 100 token transfers); the others, and BSC's fallback, use cached `eth_getLogs` scans of public nodes (`LOG_NODES` in `Insights.kt`).
- Version is set in `app/build.gradle.kts` (`versionCode` / `versionName`); Settings shows it automatically.
- Files are UTF-8 (no BOM). Some strings contain ₹, ₼, ↓, ♥ and Cyrillic / Devanagari text.

## License and credits

- Code: [MIT](LICENSE) © 2026 MalluWayne
- Icons: [Lucide](https://lucide.dev), [ISC](licenses/Lucide.txt)
- Coin icons: [cryptocurrency-icons](https://github.com/spothq/cryptocurrency-icons), CC0 1.0 (public domain)
- Network logos for NEAR, Celo, Sonic, Arbitrum, Optimism and Base: [Trust Wallet assets](https://github.com/trustwallet/assets), MIT
- Exchange marks: Binance, OKX and KuCoin from [Simple Icons](https://simpleicons.org) 16.36.0, CC0 1.0; HTX and Bitfinex use their exchange tokens' icons from cryptocurrency-icons; the other exchanges' logos are from CoinGecko's image server (see [licenses/Logos.txt](licenses/Logos.txt)). These are trademarks of their owners, shown only to identify the exchange; Batwallet is not affiliated with any exchange.
- QR codes: [ZXing](https://github.com/zxing/zxing) / [zxing-android-embedded](https://github.com/journeyapps/zxing-android-embedded), Apache 2.0
