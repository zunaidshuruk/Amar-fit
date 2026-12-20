# Security Summary

**Reviewed Files**: 36
**Issues Resolved**: 5

### Issues Resolved
| Area | File | Line | What Was Happening | Impact | Status | How It Was Fixed |
|---|---|---|---|---|---|---|
| Path Traversal in Model Import/Download | `app/src/main/java/com/example/presentation/offlineai/OfflineAiViewModel.kt` | 281, 395 | User-chosen `.litertlm` filenames from document providers or download URLs were joined directly onto the models directory without stripping directory segments or verifying canonical bounds. | High | Fixed | Added `sanitizeModelFileName` to reject `..` and non-`.litertlm` names, stripped path separators, enforced `resolveSafeModelFile` canonical directory confinement, and closed file streams via `.use { }`. |
| Unencrypted Model Size Check | `app/src/main/java/com/example/presentation/offlineai/OfflineAiViewModel.kt` | 152 | Remote model size checks accepted arbitrary URL schemes without requiring `https://` and did not guarantee `HttpURLConnection.disconnect()` on error paths. | Medium | Fixed | Enforced `urlStr.startsWith("https://")` before opening any network connection and moved `disconnect()` into a `finally` block. |
| Barcode Path / Query Injection | `app/src/main/java/com/example/data/repository/AppRepository.kt` | 1179 | Scanned barcode/QR payloads were interpolated raw into the Open Food Facts API URL path, allowing slashes or query characters to alter the endpoint path. | Medium | Fixed | Restricted scanned barcodes to `^[A-Za-z0-9._-]{1,64}$` (rejecting `..` and special characters), URL-encoded the barcode segment, and closed OkHttp responses via `.use { }`. |
| Update URL Scheme & Receiver Leak | `app/src/main/java/com/example/data/repository/UpdateChecker.kt` | 45, 100 | Update download URLs were not explicitly checked for `https://`, OkHttp response bodies stayed open, and `DownloadManager` receivers registered/unregistered on the caller `Context` rather than `applicationContext`. | Medium | Fixed | Enforced `https://` on release `.apk` URLs and before starting downloads, closed OkHttp responses with `.use { }`, and switched receiver/file operations to `applicationContext`. |
| Unencoded Notification & DM Deep-Link Parameters | `app/src/main/java/com/example/presentation/navigation/NavTabs.kt`, `NotificationHelper.kt`, `MainActivity.kt` | 36, 104, 494 | Friend display names containing `/`, spaces, or query delimiters were inserted raw into `"dm/$pairId/$name"` routes, causing route-pattern mismatches against `DM_ROUTE` or broken navigation arguments. | Low | Fixed | Added `NavTabs.dmRoute(pairId, friendName)` to URL-encode names safely within the 80-character route budget without breaking escape sequences, and ensured notification channels exist before posting message/challenge notifications. |

### Safeguards Verified
| Area | File | How It's Protected |
|---|---|---|
| Exported Components | `app/src/main/AndroidManifest.xml` | Only `MainActivity`, `PrivacyPolicyActivity`, `ViewPermissionUsageActivity`, and `MusicNotificationListenerService` are exported; receivers such as `BootReceiver` stay unexported (`exported="false"`), enforced by `SecurityGuardTest`. |
| Backup & Local Health Data | `app/src/main/AndroidManifest.xml`, `data_extraction_rules.xml`, `backup_rules.xml` | `android:allowBackup="false"` plus database and shared-preferences exclusion rules prevent unencrypted health data from leaving the device via Android Auto Backup or device transfer. |
| Intent Deep-Link Allow-List | `app/src/main/java/com/example/MainActivity.kt`, `NavTabs.kt` | Every `NAVIGATE_TO` extra is filtered through `NavTabs.isAllowedNotificationRoute(...)`, rejecting arbitrary routes, path traversal (`../`), and URI schemes. |
| Cloud Access Control & Privacy | `firestore.rules`, `BlockReport.kt`, `SocialPrivacy.kt` | Firestore rules enforce per-user authentication checks, friend/block validation, and read/write isolation for personal health, cycle, and chat collections. |
| Secrets & Key Hygiene | `.gitignore`, `SecurityGuardTest.kt` | Signing files, `google-services.json`, `.env`, and service accounts are git-ignored; `SecurityGuardTest` blocks hardcoded private keys/tokens and ensures release builds are not debuggable. |

## PoC Verification

### 1. Path Traversal via Offline Model Import or Download
#### Summary
| Field | Value |
|---|---|
| Issue Type | Path Traversal / Arbitrary File Write |
| Impact | High |
| Affected File | `app/src/main/java/com/example/presentation/offlineai/OfflineAiViewModel.kt:395` |
| Test Scenario | Document provider returns `DISPLAY_NAME = "../../../../data/user/0/com.aistudio.amarfit.app/shared_prefs/ShasthoPrefs.litertlm"` or URI ends with `../evil.litertlm`. |

#### How It Was Fixed
Added `OfflineAiViewModel.sanitizeModelFileName` to reject any name containing `..` or missing the `.litertlm` extension, strip directory separators (`/` and `\`), normalize unsafe characters, and resolve all temp/target paths through `resolveSafeModelFile`, which compares `canonicalFile.path` against the canonical `models` directory prefix.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Malicious display name `"../../.../ShasthoPrefs.litertlm"` enters `importModel(uri)` (`OfflineAiViewModel.kt:395`) | Passed to `sanitizeModelFileName(rawFileName)` |
| 2 | `trimmed.contains("..")` evaluates to `true` (`OfflineAiViewModel.kt:740`) | Returns `null` (`safeFileName == null`) |
| 3 | Import exits early with `DownloadState.Failed("Please choose a valid .litertlm model file")` before opening streams (`OfflineAiViewModel.kt:398`) | **Handled Safely** |
| 4 | Even if passed directly to `resolveSafeModelFile(dir, "../escape.litertlm")`, canonical path prefix check throws `SecurityException("Unsafe model file path")` (`OfflineAiViewModel.kt:753`) | **Blocked** |

#### Conclusion
**Fix Verified** - Verified by `OfflineAiPathSecurityTest`: neither malformed display names nor relative path segments can escape the app's `models` directory.

---

### 2. Barcode URL Path & Query Injection
#### Summary
| Field | Value |
|---|---|
| Issue Type | Outbound URL Path / Query Injection |
| Impact | Medium |
| Affected File | `app/src/main/java/com/example/data/repository/AppRepository.kt:1179` |
| Test Scenario | ML Kit barcode scanner scans a QR code containing `12345/../../search?fields=secret#frag`. |

#### How It Was Fixed
Added strict allow-list validation (`^[A-Za-z0-9._-]{1,64}$` and `!cleanBarcode.contains("..")`) in `AppRepository.lookupBarcodeProduct`, followed by `Uri.encode(cleanBarcode)`, and ensured the OkHttp response is closed using `.use { }`.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Scanned payload `"12345/../../search?fields=secret#frag"` reaches `lookupBarcodeProduct` (`AppRepository.kt:1178`) | Trimmed into `cleanBarcode` |
| 2 | Regex `^[A-Za-z0-9._-]{1,64}$` does not match `/` or `?` or `#` (`AppRepository.kt:1180`) | Validation fails cleanly |
| 3 | Method returns structured error JSON `"Invalid barcode."` without making an HTTP call (`AppRepository.kt:1181`) | **Handled Safely** |

#### Conclusion
**Fix Verified** - Arbitrary QR payloads with slashes, traversal sequences, or query parameters are rejected before constructing the Open Food Facts URL.

---

### 3. Notification / Deep-Link DM Route Breakage
#### Summary
| Field | Value |
|---|---|
| Issue Type | Route Parameter Injection / Allow-List Bypass Breakage |
| Impact | Low |
| Affected File | `app/src/main/java/com/example/presentation/navigation/NavTabs.kt:36` |
| Test Scenario | Friend name `"Ali / Khan?x=1"` or a 100+ character name passed into `"dm/$pairId/$senderName"`. |

#### How It Was Fixed
Created `NavTabs.dmRoute(pairId, friendName)` to URL-encode `friendName`, truncate encoded output cleanly to 80 characters without splitting a `%XX` triplet, and updated `NotificationHelper.showMessageNotification` and `MainActivity` to use it.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Friend name `"Ali / Khan?x=1"` passes into `NavTabs.dmRoute("u1_u2", "Ali / Khan?x=1")` (`NavTabs.kt:36`) | Encoded to `"dm/u1_u2/Ali%20%2F%20Khan%3Fx%3D1"` |
| 2 | `MainActivity` validates `NAVIGATE_TO` via `NavTabs.isAllowedNotificationRoute(route)` (`MainActivity.kt`) | Matches `DM_ROUTE` (`^dm/[A-Za-z0-9_-]{1,100}/[^/]{0,80}$`) cleanly |
| 3 | Navigation Compose decodes `{friendName}` back to `"Ali / Khan?x=1"` without misrouting | **Handled Safely** |

#### Conclusion
**Fix Verified** - Verified by `NavTabsTest.testDmRouteEncodingAndAllowlist`: special characters and long display names can no longer inject extra path segments or trigger allow-list rejection.
