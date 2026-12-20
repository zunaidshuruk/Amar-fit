# KardIQ — Google Play Store Readiness Checklist

This document separates **what is now implemented in the repository** from **manual steps you must complete in Google Play Console, Firebase, Google Cloud, and AdMob**.

## 1. Implemented in Code (Ready)

- **Target API 36 (`compileSdk = 36.1`, `targetSdk = 36`)**: meets Google Play's Android 16 requirement.
- **No self-updater / no `REQUEST_INSTALL_PACKAGES`**: removed `REQUEST_INSTALL_PACKAGES` from `AndroidManifest.xml` and gated `UpdateChecker` behind `BuildConfig.ENABLE_SELF_UPDATE = false` (default). Optional sideload builds can pass `-PenableSelfUpdate=true`.
- **R8 minification & resource shrinking enabled** for `release` builds with safe keep rules in `app/proguard-rules.pro` (Firestore models, Moshi, Retrofit, Room, Health Connect, Play Billing, Ads, ML Kit, LiteRT-LM, line numbers preserved for Play crash symbolication).
- **16 KB page size packaging**: `packaging.jniLibs.useLegacyPackaging = false` configured in `app/build.gradle.kts`.
- **Health Connect permissions trimmed & synced**:
  - Removed 4 unused permissions: `READ_SPEED`, `READ_BASAL_METABOLIC_RATE`, `WRITE_BASAL_METABOLIC_RATE`, `WRITE_TOTAL_CALORIES_BURNED`.
  - Synced `app/src/main/res/values/health_permissions.xml` with `AndroidManifest.xml` and `HealthConnectManager.REQUIRED_PERMISSIONS` + `CycleHealthConnect` (added missing declarations for `READ_RESTING_HEART_RATE`, `WRITE_BLOOD_PRESSURE`, `WRITE_BLOOD_GLUCOSE`, `WRITE_ACTIVE_CALORIES_BURNED`, `WRITE_WEIGHT`).
  - `PrivacyPolicyActivity` and `ViewPermissionUsageActivity` alias properly configured.
- **`FileProvider` paths narrowed** (`res/xml/file_paths.xml`): restricted to `exports/` (CSV) and `updates/` (sideload only) instead of `/` and `.`.
- **AI Content Policy compliance**:
  - Added **Report AI response** button (`48.dp` touch target) with reason picker and optional note in `AiMessageCard`, writing to Firestore `ai_reports`.
  - Added wellness / non-medical disclaimer captions on AI responses (`AiMessageCard`), weekly nutrition insights (`FoodLogScreen`), glucose guidance (`GlucoseLogScreen`), and cycle tracker (`CycleScreen`).
- **Notification Listener disclosure**: added an explicit disclosure dialog in `MusicControlsCard` before opening Android Notification Access settings, clarifying media-session-only use.
- **Subscriptions, Ads & Admin Panel**:
  - **Basic (Free)**: 15 AI credits/month, banner ads (`AdBanner` using Google Mobile Ads SDK), Deep Health Review and Offline AI locked.
  - **Pro (BDT 150/month, product ID `kardiq_pro_monthly`)**: ad-free, 150 AI credits/month, Deep Health Review unlocked, Offline AI locked.
  - **Max (BDT 250/month, product ID `kardiq_max_monthly`)**: ad-free, unlimited AI credits, Deep Health Review & Offline AI unlocked.
  - Real **Google Play Billing v7** integration (`PlayBillingManager`) the plan is read from Google Play on the phone (`queryPurchasesAsync`) on every start/resume, so purchase, renewal and cancellation apply automatically; purchase tokens are not stored in Firestore.
  - **Admin Panel** (`AdminSubscriptionsScreen`, visible only to verified owner `zunaid.shuruk@gmail.com` or UIDs listed in Firestore `admins/{uid}`): search/filter users, KPI/MRR summary, edit tier/status/expiry/note, reset monthly AI credits, and review/resolve `ai_reports`.
  - Zero-trust rules added to `firestore.rules` for `admins`, `subscriptions`, `ai_usage`, `purchase_verifications`, and `ai_reports`.
- **Static Privacy Policy & Account Deletion web pages**:
  - `docs/privacy.html`
  - `docs/delete-account.html`
- **Adaptive launcher icon, short title (`KardIQ`), `allowBackup="false"`, and backup exclusion rules** verified.

## 2. Manual Steps You Must Complete Before Publishing

### A. Firebase & Google Cloud
1. **Deploy updated `firestore.rules`**:
   - Publish `firestore.rules` in Firebase Console (Firestore > Rules) so `subscriptions`, `ai_usage`, `purchase_verifications`, `ai_reports`, and `admins` rules are live.
2. **Restrict API keys** (Google Cloud Console > APIs & Services > Credentials):
   - Restrict Gemini, YouTube, and Firebase Android keys to package `com.aistudio.amarfit.app` with your **upload/app-signing SHA-1** (and `.debug` for debug SHA-1).
   - Limit each key to only the required APIs and set daily quotas/budget alerts.
3. **Enable Firebase App Check** (Play Integrity provider) in monitor mode, then enforce after launch.
4. **Automated Play Billing verification (recommended before scaling)**:
   - The plan comes from Google Play on the device (not server-verified, so a rooted phone could fake it). For tamper-proof upgrades in production, add a Cloud Function / Cloud Run webhook verifying the Play purchase token via the Google Play Developer API and writing `subscriptions/{uid}` using the Admin SDK.

### B. Host Public Legal & Deletion URLs
1. In GitHub repo: **Settings > Pages > Deploy from a branch > `main` > `/docs`**.
2. Use these two URLs in Play Console:
   - Privacy Policy: `https://<your-username>.github.io/<repo>/privacy.html`
   - Account Deletion: `https://<your-username>.github.io/<repo>/delete-account.html`

### C. Google Play Billing & AdMob Setup
1. **Play Console > Monetize > Subscriptions**:
   - Create `kardiq_pro_monthly` — **BDT 150 / month** (auto-renewing base plan).
   - Create `kardiq_max_monthly` — **BDT 250 / month** (auto-renewing base plan).
2. **AdMob**:
   - Create an Android app in AdMob and a Banner ad unit.
   - Replace the default Google test IDs at release build time by setting environment variables:
     - `ADMOB_APP_ID` (format `ca-app-pub-...~...`)
     - `ADMOB_BANNER_UNIT_ID` (format `ca-app-pub-.../...`)

### D. Upload Keystore & Release Bundle (`.aab`)
1. Generate a **new private upload keystore** (never commit it to git; keep a backup in a password manager):
   ```bash
   keytool -genkey -v -keystore my-upload-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
   ```
2. Set `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` in CI/environment secrets.
3. Build the signed Play bundle:
   ```bash
   ./gradlew :app:bundleRelease
   ```
4. Opt in to **Play App Signing** when uploading the first `.aab`.
5. Keep `debug.keystore` untouched for existing sideload/debug installs.

### E. Play Console Declarations & Store Listing
- **App access**: provide a working demo account email/password for reviewers.
- **Ads**: select **Yes, my app contains ads** (Basic plan shows AdMob banners).
- **Target audience**: 18+ (recommended for health/medical/cycle tracking).
- **Content rating**: complete IARC (health & fitness, user-to-user messaging, AI chat).
- **Data safety**:
  - Collected: Name, Email, Health info, Fitness info, Photos (optional profile/meal photos), Messages, App interactions, Purchase history, Device/Advertising ID (Basic ads).
  - Encrypted in transit: Yes (HTTPS/TLS).
  - Account deletion: In-app + web URL (`delete-account.html`).
- **Health apps declaration**: mark Fitness & Nutrition, Sleep, Medical/Wellness Tracking, Cycle Tracking, NOT a medical device. Justify each remaining Health Connect permission (28 total: 17 read + 11 write + optional `READ_HEALTH_DATA_HISTORY`).
- **Store listing assets**:
  - App name: `KardIQ` (≤ 30 chars)
  - Short description (≤ 80 chars) & Full description (≤ 4,000 chars) — frame as wellness tracking, never diagnosis/treatment.
  - Icon: 512×512 PNG
  - Feature graphic: 1024×500 PNG
  - Minimum 2 phone screenshots (6–8 recommended: Today, Nutrition, Sleep, Health, Assistant, Subscription Plans, Friends).
- **Closed testing (personal developer account)**: 12 real testers opted in for **14 continuous days** before applying for production access.

## 3. Remaining Health Connect Permissions Justification Summary
- **Activity & Fitness**: `READ_STEPS`, `READ_DISTANCE`, `READ_EXERCISE`, `WRITE_EXERCISE`, `READ_ACTIVE_CALORIES_BURNED`, `WRITE_ACTIVE_CALORIES_BURNED`, `READ_TOTAL_CALORIES_BURNED`
- **Nutrition & Hydration**: `READ_NUTRITION`, `WRITE_NUTRITION`, `READ_HYDRATION`, `WRITE_HYDRATION`
- **Sleep & Mindfulness**: `READ_SLEEP`, `WRITE_SLEEP`, `READ_MINDFULNESS`, `WRITE_MINDFULNESS`
- **Vitals & Body**: `READ_HEART_RATE`, `READ_RESTING_HEART_RATE`, `READ_HEART_RATE_VARIABILITY`, `READ_OXYGEN_SATURATION`, `READ_SKIN_TEMPERATURE`, `READ_RESPIRATORY_RATE`, `READ_BLOOD_PRESSURE`, `WRITE_BLOOD_PRESSURE`, `READ_BLOOD_GLUCOSE`, `WRITE_BLOOD_GLUCOSE`, `WRITE_WEIGHT`
- **Cycle Tracking (Optional)**: `READ_MENSTRUATION`, `WRITE_MENSTRUATION`
- **History (Optional, requested separately from Settings)**: `READ_HEALTH_DATA_HISTORY`
