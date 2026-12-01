# PRD: DigiEye Phone Commands Expansion

## Introduction

DigiEye currently supports X/Twitter, file management, audio recording, and screen description — 44 intents total. This expansion adds comprehensive phone automation so a blind user can handle daily smartphone tasks entirely by voice: making calls, messaging via WhatsApp and SMS, managing notifications, controlling system settings, launching apps, getting directions, and managing calendar/email via Google services.

The approach is hybrid: use Android Intents and system APIs for reliable standard actions (calls, SMS, app launch, system toggles), and accessibility tree parsing for in-app interactions where APIs don't reach (reading WhatsApp conversations, navigating Gmail threads). Default behavior is shallow (intent-based), escalating to deeper in-app navigation only when the user explicitly requests it.

## Goals

- Cover the most common daily smartphone tasks a blind user needs
- Maintain sub-second response times by using Android APIs/Intents where possible (no accessibility tree parsing needed)
- Provide dedicated adapters for frequently-used apps (WhatsApp, Gmail, Phone/Contacts, Google Calendar, Google Maps) with structured parsing
- Support generic app launching and shallow interaction for any installed app
- Keep the existing fallback: `describe_screen` + `general_question` cover anything not explicitly supported
- All new commands work through the existing Realtime API voice pipeline

## User Stories

### Phase 1: Phone Calls & Contacts

#### US-001: Make a phone call by contact name
**Description:** As a blind user, I want to say "call Mom" and have DigiEye place the call so I don't need to navigate the phone app.

**Acceptance Criteria:**
- [ ] Resolve contact name to phone number via Android ContactsContract
- [ ] Handle multiple numbers for one contact (ask "home or mobile?")
- [ ] Place call using `ACTION_CALL` intent (requires CALL_PHONE permission)
- [ ] Confirm contact before dialing: "Calling Mom on mobile — 555-1234"
- [ ] Handle "contact not found" gracefully with suggestions

#### US-002: Make a phone call by number
**Description:** As a blind user, I want to say "call 555-1234" and have DigiEye dial it directly.

**Acceptance Criteria:**
- [ ] Parse phone number from voice input
- [ ] Place call using `ACTION_CALL` intent
- [ ] Read number back for confirmation before dialing

#### US-003: Answer or reject incoming call
**Description:** As a blind user, I want to say "answer" or "reject" when a call comes in, and optionally send a quick SMS reply.

**Acceptance Criteria:**
- [ ] Detect incoming call via TelephonyManager/PhoneStateListener
- [ ] Announce caller name (lookup via ContactsContract) or number
- [ ] Answer call via TelecomManager `acceptRingingCall()` (API 26+)
- [ ] Reject call via TelecomManager `endCall()`
- [ ] Optional: "reject with message" sends SMS via `SmsManager`

#### US-004: Toggle speakerphone
**Description:** As a blind user, I want to say "speakerphone on" during a call.

**Acceptance Criteria:**
- [ ] Toggle speakerphone via `AudioManager.setSpeakerphoneOn()`
- [ ] Confirm state: "Speakerphone is now on/off"

#### US-005: Search contacts
**Description:** As a blind user, I want to say "find contact John" to look up someone's info.

**Acceptance Criteria:**
- [ ] Query ContactsContract by display name (fuzzy match)
- [ ] Return name, phone numbers, email if available
- [ ] Handle no results gracefully
- [ ] Support "add contact" by launching contact creation intent

#### US-006: View recent calls
**Description:** As a blind user, I want to say "show recent calls" to hear who called me.

**Acceptance Criteria:**
- [ ] Query CallLog.Calls content provider
- [ ] Return last 10 calls: name/number, type (missed/incoming/outgoing), time
- [ ] Support "call back" by index: "call back number 3"

### Phase 2: SMS & WhatsApp Messaging

#### US-007: Send SMS
**Description:** As a blind user, I want to say "text Mom I'll be home at 6" and have it sent.

**Acceptance Criteria:**
- [ ] Resolve contact name to phone number
- [ ] Send via `SmsManager.sendTextMessage()`
- [ ] Confirm before sending: "Send to Mom: I'll be home at 6?"
- [ ] Report delivery status
- [ ] Handle long messages (multi-part SMS)

#### US-008: Read recent SMS
**Description:** As a blind user, I want to say "read my texts" to hear recent messages.

**Acceptance Criteria:**
- [ ] Query SMS content provider (`content://sms/inbox`)
- [ ] Return last 5 messages: sender name, time, body
- [ ] Support "read more" for next batch
- [ ] Support "reply to that" after reading

#### US-009: WhatsApp — read recent messages (dedicated adapter)
**Description:** As a blind user, I want to say "check my WhatsApp" and hear recent conversations.

**Acceptance Criteria:**
- [ ] Launch WhatsApp via package manager if not open
- [ ] Parse accessibility tree for conversation list (WhatsAppAdapter)
- [ ] Extract: contact name, last message preview, timestamp, unread count
- [ ] Read top 5 conversations with unread messages first
- [ ] Support "open chat with Mom" to navigate into a conversation

#### US-010: WhatsApp — read conversation
**Description:** As a blind user, I want to hear the messages in a specific WhatsApp chat.

**Acceptance Criteria:**
- [ ] Navigate to specific chat via accessibility actions
- [ ] Parse message bubbles from accessibility tree: sender, text, time
- [ ] Read last 10 messages in order
- [ ] Support "read more" for older messages
- [ ] Detect media messages: "Mom sent a photo" / "Voice message from Mom"

#### US-011: WhatsApp — send message
**Description:** As a blind user, I want to say "send WhatsApp to Mom saying I'm fine."

**Acceptance Criteria:**
- [ ] If chat already open, set text in compose field + tap send via accessibility
- [ ] If not in chat, navigate to contact's chat first
- [ ] Confirm before sending: "Send to Mom on WhatsApp: I'm fine?"
- [ ] Fall back to `ACTION_SEND` intent with WhatsApp package if accessibility fails

#### US-012: WhatsApp — play voice messages
**Description:** As a blind user, I want to hear voice messages people sent me on WhatsApp.

**Acceptance Criteria:**
- [ ] Detect voice message nodes in accessibility tree
- [ ] Tap play button via accessibility action
- [ ] Announce "Playing voice message from Mom"
- [ ] Pause DigiEye audio output during playback

### Phase 3: Notifications

#### US-013: Read notifications
**Description:** As a blind user, I want to say "read my notifications" to hear what I've missed.

**Acceptance Criteria:**
- [ ] Access notifications via NotificationListenerService
- [ ] Read app name, title, text for each notification
- [ ] Group by app: "3 from WhatsApp, 2 from Gmail, 1 missed call"
- [ ] Support "read WhatsApp notifications" for filtered view
- [ ] Most recent first

#### US-014: Act on notification
**Description:** As a blind user, I want to say "open that" after hearing a notification to jump to it.

**Acceptance Criteria:**
- [ ] Fire the notification's PendingIntent (contentIntent)
- [ ] Support notification actions: "reply", "mark as read", "dismiss"
- [ ] Support "dismiss all notifications"
- [ ] Support "dismiss notification 3" by index

#### US-015: Announce important notifications proactively
**Description:** As a blind user, I want DigiEye to announce calls, urgent messages, and important notifications even when I haven't asked.

**Acceptance Criteria:**
- [ ] Configurable priority filter: calls always, messages optional, other apps optional
- [ ] Announce during idle state only (don't interrupt active conversation)
- [ ] Use audio cue before announcement
- [ ] Settings: "turn on/off proactive notifications"
- [ ] Respect Do Not Disturb

### Phase 4: App Launching & Navigation

#### US-016: Launch any app by name
**Description:** As a blind user, I want to say "open YouTube" and have it launch.

**Acceptance Criteria:**
- [ ] Resolve app name to package via PackageManager (fuzzy match on app label)
- [ ] Launch via `getLaunchIntentForPackage()`
- [ ] Confirm: "Opening YouTube"
- [ ] Handle not installed: "YouTube isn't installed on your phone"
- [ ] Support common aliases: "camera" → Camera app, "browser" → Chrome

#### US-017: List installed apps
**Description:** As a blind user, I want to say "what apps do I have" to hear installed apps.

**Acceptance Criteria:**
- [ ] Query PackageManager for launchable apps
- [ ] Read names alphabetically or by most recently used
- [ ] Support filtering: "do I have Spotify?"

#### US-018: Navigate within any app (explicit deep mode)
**Description:** As a blind user, I want to say "tap the search button" or "scroll down" when I explicitly need to interact with an app's UI.

**Acceptance Criteria:**
- [ ] Only activate when user gives explicit UI commands (tap, scroll, type, select)
- [ ] Use accessibility service to find nodes by text/description
- [ ] Support: tap (by label), scroll (up/down/left/right), type text, go back
- [ ] Announce result: "Tapped Search. Screen now shows search results."
- [ ] Auto-describe screen after navigation action

#### US-019: Switch between recent apps
**Description:** As a blind user, I want to say "switch to WhatsApp" or "go back to the last app."

**Acceptance Criteria:**
- [ ] "Switch to [app]" → launch app (brings existing instance to front)
- [ ] "Last app" / "switch back" → `performGlobalAction(GLOBAL_ACTION_RECENTS)` + select
- [ ] "Go home" → `performGlobalAction(GLOBAL_ACTION_HOME)`

### Phase 5: System Controls

#### US-020: Volume control
**Description:** As a blind user, I want to say "volume up" or "set volume to 50%."

**Acceptance Criteria:**
- [ ] Adjust via `AudioManager.adjustStreamVolume()` or `setStreamVolume()`
- [ ] Support: media volume, ring volume, alarm volume
- [ ] Support relative ("louder", "quieter") and absolute ("volume 50%")
- [ ] Announce new level: "Media volume is now 70%"
- [ ] Support mute/unmute

#### US-021: Wi-Fi and Bluetooth toggles
**Description:** As a blind user, I want to say "turn off Wi-Fi" or "connect Bluetooth."

**Acceptance Criteria:**
- [ ] Toggle Wi-Fi via Settings panel intent (Android 10+) or WifiManager (older)
- [ ] Toggle Bluetooth via BluetoothAdapter
- [ ] Report current state: "Wi-Fi is now off"
- [ ] "Is Wi-Fi on?" → query and report status
- [ ] List paired Bluetooth devices on request

#### US-022: Battery and phone status
**Description:** As a blind user, I want to say "battery level" or "what's my phone status."

**Acceptance Criteria:**
- [ ] Read battery percentage and charging state via BatteryManager
- [ ] "Phone status" includes: battery, Wi-Fi (connected network name), Bluetooth (on/off + connected device), cellular signal strength, storage remaining
- [ ] Support "what time is it" (already partially covered by general question, but should be instant)

#### US-023: Brightness control
**Description:** As a blind user, I want to say "brightness max" (e.g., to show screen to someone sighted).

**Acceptance Criteria:**
- [ ] Adjust via `Settings.System.SCREEN_BRIGHTNESS` (requires WRITE_SETTINGS)
- [ ] Support: "brightness up/down", "brightness max/min", "auto brightness"
- [ ] Announce change

#### US-024: Do Not Disturb
**Description:** As a blind user, I want to say "turn on do not disturb."

**Acceptance Criteria:**
- [ ] Toggle via NotificationManager DND policy (requires notification policy access)
- [ ] Support "do not disturb on/off"
- [ ] Report current state

#### US-025: Flashlight
**Description:** As a blind user, I want to say "flashlight on" (useful for signaling or helping sighted people nearby).

**Acceptance Criteria:**
- [ ] Toggle via `CameraManager.setTorchMode()`
- [ ] Confirm: "Flashlight is on/off"

### Phase 6: Google Calendar

#### US-026: Check today's schedule
**Description:** As a blind user, I want to say "what's on my calendar today" and hear my events.

**Acceptance Criteria:**
- [ ] Query Google Calendar via CalendarContract content provider
- [ ] Read events for today: title, time, location, duration
- [ ] Support "what's tomorrow" and "what's this week"
- [ ] Handle all-day events: "You have an all-day event: a birthday"

#### US-027: Create calendar event
**Description:** As a blind user, I want to say "add a doctor appointment tomorrow at 3pm."

**Acceptance Criteria:**
- [ ] Parse date, time, and title from voice input (GPT handles NLU)
- [ ] Insert via CalendarContract or `ACTION_INSERT` intent
- [ ] Confirm: "Added Doctor appointment tomorrow, Tuesday March 30 at 3:00 PM"
- [ ] Support optional: location, duration, reminder

#### US-028: Set alarm or timer
**Description:** As a blind user, I want to say "set alarm for 7am" or "set timer for 10 minutes."

**Acceptance Criteria:**
- [ ] Alarm via `AlarmClock.ACTION_SET_ALARM` intent
- [ ] Timer via `AlarmClock.ACTION_SET_TIMER` intent
- [ ] Confirm: "Alarm set for 7:00 AM" / "Timer set for 10 minutes"
- [ ] Support "cancel alarm" via `ACTION_DISMISS_ALARM`

#### US-029: Set reminder
**Description:** As a blind user, I want to say "remind me to take my medicine at 8pm."

**Acceptance Criteria:**
- [ ] Create calendar event with reminder/alert at specified time
- [ ] Or use AlarmManager for local notification-based reminder
- [ ] Confirm: "Reminder set: Take medicine at 8:00 PM"
- [ ] Proactive notification announces reminder when it fires

### Phase 7: Gmail (Dedicated Adapter)

#### US-030: Check inbox
**Description:** As a blind user, I want to say "check my email" and hear recent messages.

**Acceptance Criteria:**
- [ ] Launch Gmail, parse accessibility tree via GmailAdapter
- [ ] Extract: sender, subject, preview text, time, unread flag
- [ ] Read top 5 unread emails first, then recent read emails
- [ ] Support "read more" for next batch

#### US-031: Read full email
**Description:** As a blind user, I want to say "read email 2" to hear the full message.

**Acceptance Criteria:**
- [ ] Navigate to email via accessibility action (tap)
- [ ] Parse email body from accessibility tree
- [ ] Read: from, subject, date, then body text
- [ ] Handle long emails: paginate, "read more"
- [ ] Announce attachments: "This email has 2 attachments: report.pdf and photo.jpg"

#### US-032: Reply to email
**Description:** As a blind user, I want to say "reply saying thanks, I'll review it tomorrow."

**Acceptance Criteria:**
- [ ] Tap reply button via accessibility
- [ ] Set reply text in compose field
- [ ] Confirm before sending: "Reply to John: Thanks, I'll review it tomorrow. Send?"
- [ ] Tap send via accessibility action
- [ ] Fallback: `ACTION_SENDTO` intent with `mailto:` URI

#### US-033: Compose new email
**Description:** As a blind user, I want to say "email John about the meeting."

**Acceptance Criteria:**
- [ ] Resolve "John" to email address via ContactsContract
- [ ] Launch compose via `ACTION_SENDTO` intent with `mailto:` URI + subject
- [ ] Dictate body via voice
- [ ] Confirm full email before sending
- [ ] Support CC/BCC if explicitly stated

#### US-034: Delete or archive email
**Description:** As a blind user, I want to say "delete that email" or "archive it."

**Acceptance Criteria:**
- [ ] Execute delete/archive via accessibility action on currently open email
- [ ] Confirm: "Email archived" / "Email deleted"
- [ ] Return to inbox after action

### Phase 8: Google Maps / Directions

#### US-035: Get directions
**Description:** As a blind user, I want to say "how do I get to the pharmacy" and hear a summary.

**Acceptance Criteria:**
- [ ] Query via Google Maps Directions API (or launch Maps intent and parse)
- [ ] Return text summary: estimated time, distance, key steps
- [ ] Support transport mode: "walk to", "drive to", "bus to"
- [ ] Default to walking if not specified
- [ ] "Open in Maps" option to hand off to Google Maps app

#### US-036: Find nearby places
**Description:** As a blind user, I want to say "what pharmacies are nearby."

**Acceptance Criteria:**
- [ ] Query Google Maps/Places API with current location + category
- [ ] Return top 3-5 results: name, distance, rating, open/closed
- [ ] Support "get directions to [result]" follow-up
- [ ] Requires location permission

#### US-037: What's my location
**Description:** As a blind user, I want to say "where am I" (geographical).

**Acceptance Criteria:**
- [ ] Get current location via FusedLocationProviderClient
- [ ] Reverse geocode to address via Geocoder
- [ ] Read: street address, neighborhood, city
- [ ] Distinguish from existing `WhereAmI` intent (app context) — route based on whether user seems to mean physical or app location

### Phase 9: Web Browsing (Lightweight)

#### US-038: Web search
**Description:** As a blind user, I want to say "search the web for accessible recipe apps" and hear results.

**Acceptance Criteria:**
- [ ] Query via Google Custom Search API or parse Google search results
- [ ] Read top 3-5 results: title + snippet
- [ ] Support "open result 2" → launch URL in browser
- [ ] Alternatively, GPT answers web-knowledge questions directly (already supported via general_question) — this is for when user explicitly wants web results

#### US-039: Read web page
**Description:** As a blind user, I want to say "read that page" after opening a link to hear its content.

**Acceptance Criteria:**
- [ ] When browser is active, parse accessibility tree for page content
- [ ] Extract main text content (skip nav, ads, boilerplate)
- [ ] Read in chunks with "read more" support
- [ ] Summarize option: "summarize this page" sends content to GPT

## Functional Requirements

### Adapters (New)

- FR-1: Create `PhoneAdapter.kt` — call placement (ACTION_CALL), call state management, speakerphone control, call log queries
- FR-2: Create `ContactsAdapter.kt` — ContactsContract queries with fuzzy name matching, phone/email resolution, contact creation
- FR-3: Create `SmsAdapter.kt` — send via SmsManager, read inbox via content provider, delivery tracking
- FR-4: Create `WhatsAppAdapter.kt` — accessibility tree parsing for WhatsApp conversation list, chat messages, compose/send actions, voice message detection
- FR-5: Create `NotificationAdapter.kt` — NotificationListenerService bridge, notification reading/grouping, action execution, proactive announcement
- FR-6: Create `AppLauncherAdapter.kt` — PackageManager queries, fuzzy name matching with aliases, launch intents
- FR-7: Create `SystemControlsAdapter.kt` — volume, brightness, Wi-Fi, Bluetooth, battery, DND, flashlight
- FR-8: Create `CalendarAdapter.kt` — CalendarContract queries and inserts, alarm/timer via AlarmClock intents, reminder creation
- FR-9: Create `GmailAdapter.kt` — accessibility tree parsing for Gmail inbox, email reading, compose/reply/archive via accessibility actions
- FR-10: Create `MapsAdapter.kt` — Google Directions API queries, Places API nearby search, geocoding, location services
- FR-11: Create `NavigationAdapter.kt` — generic accessibility-based app navigation (tap by label, scroll, type, go back) for explicit deep-mode commands
- FR-12: Create `WebBrowserAdapter.kt` — accessibility tree parsing for browser content, web search API queries

### Intents (New — estimated ~60 new intents)

- FR-13: Add Phone domain intents: `PhoneCall(contact/number)`, `PhoneAnswer`, `PhoneReject`, `PhoneRejectWithMessage(text)`, `PhoneSpeakerToggle(on/off)`, `PhoneRecentCalls`, `PhoneCallBack(index)`
- FR-14: Add Contact intents: `ContactSearch(name)`, `ContactAdd`, `ContactDetails(name)`
- FR-15: Add SMS intents: `SmsSend(contact, message)`, `SmsRead`, `SmsReadMore`, `SmsReply(message)`
- FR-16: Add WhatsApp intents: `WhatsAppCheck`, `WhatsAppOpenChat(contact)`, `WhatsAppReadChat`, `WhatsAppReadMore`, `WhatsAppSend(contact, message)`, `WhatsAppPlayVoice`, `WhatsAppReply(message)`
- FR-17: Add Notification intents: `NotificationRead`, `NotificationReadApp(app)`, `NotificationOpen(index)`, `NotificationDismiss(index)`, `NotificationDismissAll`, `NotificationToggleProactive(on/off)`
- FR-18: Add App intents: `AppLaunch(name)`, `AppList`, `AppSearch(name)`, `AppSwitchBack`, `AppGoHome`
- FR-19: Add Navigation intents: `NavTap(label)`, `NavScroll(direction)`, `NavType(text)`, `NavSelect(item)`, `NavBack`
- FR-20: Add System intents: `SystemVolume(stream, level/direction)`, `SystemMute(on/off)`, `SystemWifi(on/off/status)`, `SystemBluetooth(on/off/status)`, `SystemBluetoothDevices`, `SystemBattery`, `SystemPhoneStatus`, `SystemBrightness(level/direction)`, `SystemDnd(on/off)`, `SystemFlashlight(on/off)`, `SystemTime`
- FR-21: Add Calendar intents: `CalendarToday`, `CalendarTomorrow`, `CalendarWeek`, `CalendarAddEvent(title, datetime, location)`, `AlarmSet(time)`, `AlarmCancel`, `TimerSet(duration)`, `ReminderSet(text, datetime)`
- FR-22: Add Gmail intents: `GmailCheck`, `GmailRead(index)`, `GmailReadMore`, `GmailReply(message)`, `GmailCompose(to, subject, body)`, `GmailDelete`, `GmailArchive`
- FR-23: Add Maps intents: `MapsDirections(destination, mode)`, `MapsNearby(category)`, `MapsWhereAmI`
- FR-24: Add Web intents: `WebSearch(query)`, `WebOpenResult(index)`, `WebReadPage`, `WebSummarizePage`

### Tool Definitions

- FR-25: Add all new intents to `ToolDefinitions.kt` in both Chat Completions and Realtime API formats
- FR-26: Update system instructions to cover all new domains

### Orchestrator

- FR-27: Extend `routeIntent()` in `DigiEyeOrchestrator.kt` with new domain routing
- FR-28: Add domain tracking for new domains: "phone", "sms", "whatsapp", "notifications", "calendar", "gmail", "maps", "web"
- FR-29: Context-aware help per domain

### Permissions

- FR-30: Add to manifest and config plugin: `CALL_PHONE`, `READ_CALL_LOG`, `READ_CONTACTS`, `SEND_SMS`, `READ_SMS`, `ACCESS_FINE_LOCATION`, `WRITE_SETTINGS`, `BIND_NOTIFICATION_LISTENER_SERVICE`, `READ_CALENDAR`, `WRITE_CALENDAR`
- FR-31: Runtime permission request flow with voice guidance: "DigiEye needs permission to make calls. Say 'allow' or 'deny.'"

### Services

- FR-32: Implement `DigiEyeNotificationListener` extending `NotificationListenerService`
- FR-33: Register notification listener in manifest

## Non-Goals

- No telephony call recording (legal complexity)
- No automated social media posting beyond X (already implemented)
- No payment or banking app interactions
- No turn-by-turn live navigation (just summary directions)
- No reading/sending MMS (images via SMS) — voice + text only
- No email attachment downloading or previewing
- No WhatsApp calling (voice/video) — use native phone calls
- No app installation or uninstallation
- No lock screen or authentication management
- No multi-language voice support (English only for now)

## Technical Considerations

- **Accessibility tree fragility:** WhatsApp, Gmail, and browser adapters depend on current UI structure. Version updates may break parsing. Each adapter should have a `SUPPORTED_VERSIONS` note and graceful fallback to `describe_screen`.
- **Android API levels:** Some APIs require Android 10+ (Wi-Fi toggle panel), Android 8+ (TelecomManager). Minimum API should be 26 (Android 8) per existing Expo config.
- **Permission UX:** Many new permissions needed. Should request progressively — only when user first tries a feature, not all at once. Voice-guided permission flow.
- **NotificationListenerService:** Requires user to manually enable in Android Settings > Special app access. DigiEye should detect if not enabled and guide user through setup.
- **Google APIs:** Maps Directions API and Places API require API keys and have usage costs. Calendar and Gmail use on-device ContentProviders (free, no API key).
- **Contact resolution:** Fuzzy matching on contact names is critical for voice UX. Use Levenshtein distance or phonetic matching (Soundex/Metaphone) since voice input often mangles names.
- **Battery impact:** NotificationListenerService runs persistently. Monitor battery impact and allow user to disable.
- **Existing adapter pattern:** Follow the same pattern as `XAdapter.kt` and `FileAdapter.kt` — each adapter is a Kotlin class instantiated by the Orchestrator, with methods that return String results read back to the user.

## Design Considerations

- **Navigation depth default:** All commands default to shallow (intent-based) execution. Deep navigation (tap/scroll/type) only activates when user gives explicit UI commands like "tap the search button" or "scroll down."
- **Confirmation pattern:** Destructive or external actions (send message, place call, send email, delete) always confirm before executing. Read-only actions (check inbox, battery level) execute immediately.
- **Domain context:** Saying "reply" after reading an email should reply to that email. After reading a WhatsApp message, "reply" goes to WhatsApp. Domain tracking in ConversationState handles this.
- **Proactive notifications:** Off by default. When enabled, only announced during IDLE state with a distinct audio cue prefix.

## Success Metrics

- User can complete a phone call (search contact + dial + speakerphone) in under 10 seconds of voice interaction
- User can send a WhatsApp message to a known contact in a single voice command
- System control commands (volume, battery, Wi-Fi) execute in under 1 second
- Notification reading covers 95%+ of notification content (no "unknown notification" fallbacks)
- Zero permission-related crashes — all permissions requested gracefully before use
- Adapter failures (accessibility tree parsing) gracefully fall back to screen description

## Open Questions

1. Should WhatsApp adapter attempt to work with WhatsApp Business as well, or just regular WhatsApp?
2. For Gmail, should we also support Outlook/other email apps, or start Gmail-only?
3. Should "where am I" default to physical location or app context? (Currently: app context. Proposed: infer from context — if user was just navigating, physical; if using an app feature, app context.)
4. Should proactive notification reading integrate with the Realtime API session (interrupt current audio) or queue until session is idle?
5. What should happen when a phone call comes in during an active DigiEye voice session? (Proposed: pause session, announce caller, resume after call ends.)
