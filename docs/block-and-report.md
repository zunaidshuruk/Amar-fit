# Block and report (sprint BM part 2, 2026-12-13)

## What a person can do
* **Report** someone from the friends list, a message thread (three dots, top right), an incoming friend request (three dots) or the
  leaderboard (three dots on another person's row). Pick a reason (harassment, spam, inappropriate name or content, impersonation,
  other), optionally add a note (500 characters) and optionally block them at the same time.
* **Block** from the same places. The block ends any friendship or pending request, and afterwards the blocked person cannot send
  friend requests, messages or kudos, or read the blocker's daily progress. They are not told. The blocker no longer sees them on the
  leaderboard or in challenge lists.
* **Unblock** in Friends > Requests > Blocked. Unblocking does not bring the friendship back.

## Data
| Path | Written by | Read by |
|---|---|---|
| `blocks/{blockerUid}_{blockedUid}` (`blockerUid`, `blockedUid`, `blockedName`, `createdAt`) | the blocker | the blocker only; the other rules check that the document exists |
| `reports/{reporterUid}_{reportedUid}` (`reporterUid`, `reportedUid`, `reason`, `note`, `source`, `createdAt`) | the reporter, once per person | nobody in the app; the project owner in the Firebase console |
| `users/{uid}/reported/{reportedUid}` | the reporter (private reminder that a report was sent) | the reporter |

Code: `data/social/BlockReport.kt` (pure rules, tested), `FirebaseManager.blockUser / unblockUser / getBlockedUsers / reportUser`,
`ShasthoViewModel.blockUser / unblockUser / reportUser`, `presentation/social/BlockReportDialogs.kt`.

## Firestore rules (must be published in the console, the app does not work without them)
`firestore.rules` gained: the `blocks` and `reports` collections, and a block check in four existing rules: friend request create,
kudos create, direct message create and `friend_stats` read. Until the rules are published, **blocking and reporting show "Couldn't ..."**
(the writes are refused) and nothing else changes.

## Who reads the reports
Open the Firebase console > Firestore > `reports`. Each document names the reporter and the reported person by uid; look the person up in
`public_profiles/{uid}` (name, friend code). The app takes no automatic action. Suggested handling: for a clear violation, remove the
account's `public_profiles` document and ask the user to stop (a proper moderation tool needs a server and is not built). Reports
are kept after the reporter deletes their account (the privacy policy says so).

## Test on two phones (A and B, friends)
1. A opens B's card in Friends, taps **Report**, picks a reason, leaves "Also block" ticked, sends. A sees "Thanks. We have received your report." and "B is blocked."; B disappears from A's friends, leaderboard and challenges. In the console `reports/A_B` and `blocks/A_B` exist.
2. B tries to send A a friend request with A's code: B sees "Couldn't send the request." (no hint that B is blocked). B cannot message A (the old thread is gone) and cannot send kudos.
3. A reports B again (Leaderboard row > Report): "You have already reported this person."
4. A opens Friends > Requests > Blocked > **Unblock** B. B can now send a request again.
5. A opens a chat with B (friends again), taps the three dots > **Block**: the chat closes.
6. Delete A's account (test account): `blocks` written by A are gone; `reports/A_B` stays.

## Not built (decide later)
* A report button on a single message (the chat menu reports the person, with source "message").
* Hiding a blocker from a blocked person's leaderboard: the leaderboard is public by design; a person who does not want to be seen can switch "Show me on the leaderboard" off.
* Automatic action on reports, and a place in the app to see report status.
