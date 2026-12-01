package com.digieye.core

sealed class DigiEyeIntent {

    // --- X domain ---
    data class XCheckMentions(val count: Int? = null) : DigiEyeIntent()
    data class XReadPost(val index: Int? = null) : DigiEyeIntent()
    data class XDraftReply(val text: String) : DigiEyeIntent()
    object XConfirmPost : DigiEyeIntent()
    data class XSearch(val query: String) : DigiEyeIntent()
    object XReadTimeline : DigiEyeIntent()

    // --- File domain ---
    object FileListRecent : DigiEyeIntent()
    data class FileSearch(val query: String) : DigiEyeIntent()
    data class FileOpen(val index: Int? = null, val name: String? = null) : DigiEyeIntent()
    object FileSummarize : DigiEyeIntent()
    data class FileNavigate(val direction: Direction = Direction.NEXT) : DigiEyeIntent()
    data class FileCreate(val name: String, val content: String = "") : DigiEyeIntent()
    data class FileAppend(val content: String) : DigiEyeIntent()
    data class FileEdit(val content: String) : DigiEyeIntent()
    data class DirectoryCreate(val name: String) : DigiEyeIntent()
    data class DirectoryNavigate(val name: String) : DigiEyeIntent()
    object DirectoryUp : DigiEyeIntent()
    object DirectoryList : DigiEyeIntent()
    object FilePlay : DigiEyeIntent()
    data class FileRename(val newName: String) : DigiEyeIntent()
    data class FileMove(val destination: String) : DigiEyeIntent()
    data class DirectoryRename(val newName: String) : DigiEyeIntent()

    // --- Phone domain ---
    data class PhoneCall(val contact: String? = null, val number: String? = null) : DigiEyeIntent()
    object PhoneAnswer : DigiEyeIntent()
    object PhoneReject : DigiEyeIntent()
    data class PhoneRejectWithMessage(val message: String) : DigiEyeIntent()
    data class PhoneSpeakerToggle(val enabled: Boolean) : DigiEyeIntent()
    object PhoneRecentCalls : DigiEyeIntent()
    data class PhoneCallBack(val index: Int) : DigiEyeIntent()

    // --- Contact domain ---
    data class ContactSearch(val name: String) : DigiEyeIntent()
    object ContactAdd : DigiEyeIntent()
    data class ContactDetails(val name: String) : DigiEyeIntent()

    // --- SMS domain ---
    data class SmsSend(val contact: String, val message: String) : DigiEyeIntent()
    object SmsRead : DigiEyeIntent()
    object SmsReadMore : DigiEyeIntent()
    data class SmsReply(val message: String) : DigiEyeIntent()

    // --- WhatsApp domain ---
    object WhatsAppCheck : DigiEyeIntent()
    data class WhatsAppOpenChat(val contact: String) : DigiEyeIntent()
    object WhatsAppReadChat : DigiEyeIntent()
    object WhatsAppReadMore : DigiEyeIntent()
    data class WhatsAppSend(val contact: String, val message: String) : DigiEyeIntent()
    object WhatsAppPlayVoice : DigiEyeIntent()
    data class WhatsAppReply(val message: String) : DigiEyeIntent()

    // --- Notification domain ---
    object NotificationRead : DigiEyeIntent()
    data class NotificationReadApp(val app: String) : DigiEyeIntent()
    data class NotificationOpen(val index: Int) : DigiEyeIntent()
    data class NotificationDismiss(val index: Int) : DigiEyeIntent()
    object NotificationDismissAll : DigiEyeIntent()
    data class NotificationToggleProactive(val enabled: Boolean) : DigiEyeIntent()

    // --- App domain ---
    data class AppLaunch(val name: String) : DigiEyeIntent()
    object AppList : DigiEyeIntent()
    data class AppSearch(val name: String) : DigiEyeIntent()
    object AppSwitchBack : DigiEyeIntent()
    object AppGoHome : DigiEyeIntent()

    // --- Navigation domain ---
    data class NavTap(val label: String) : DigiEyeIntent()
    data class NavScroll(val direction: String) : DigiEyeIntent()
    data class NavType(val text: String) : DigiEyeIntent()
    data class NavSelect(val item: String) : DigiEyeIntent()
    object NavBack : DigiEyeIntent()

    // --- System control domain ---
    data class SystemVolume(val stream: String? = null, val level: String? = null) : DigiEyeIntent()
    data class SystemWifi(val action: String) : DigiEyeIntent()
    data class SystemBluetooth(val action: String) : DigiEyeIntent()
    object SystemBluetoothDevices : DigiEyeIntent()
    object SystemBattery : DigiEyeIntent()
    object SystemPhoneStatus : DigiEyeIntent()
    data class SystemBrightness(val level: String) : DigiEyeIntent()
    data class SystemDnd(val enabled: Boolean) : DigiEyeIntent()
    data class SystemFlashlight(val enabled: Boolean) : DigiEyeIntent()
    object SystemTime : DigiEyeIntent()

    // --- Calendar domain ---
    object CalendarToday : DigiEyeIntent()
    object CalendarTomorrow : DigiEyeIntent()
    object CalendarWeek : DigiEyeIntent()
    data class CalendarAddEvent(val title: String, val datetime: String, val location: String? = null) : DigiEyeIntent()

    // --- Alarm and Timer domain ---
    data class AlarmSet(val time: String) : DigiEyeIntent()
    object AlarmCancel : DigiEyeIntent()
    data class TimerSet(val duration: String) : DigiEyeIntent()
    data class ReminderSet(val text: String, val datetime: String) : DigiEyeIntent()

    // --- Maps domain ---
    data class MapsDirections(val destination: String, val mode: String? = null) : DigiEyeIntent()
    data class MapsNearby(val category: String) : DigiEyeIntent()
    object MapsWhereAmI : DigiEyeIntent()

    // --- Web domain ---
    data class WebSearch(val query: String) : DigiEyeIntent()
    data class WebOpenResult(val index: Int) : DigiEyeIntent()
    object WebReadPage : DigiEyeIntent()
    object WebSummarizePage : DigiEyeIntent()

    // --- Gmail domain ---
    object GmailCheck : DigiEyeIntent()
    data class GmailRead(val index: Int) : DigiEyeIntent()
    object GmailReadMore : DigiEyeIntent()
    data class GmailReply(val message: String) : DigiEyeIntent()
    data class GmailCompose(val to: String, val subject: String? = null, val body: String? = null) : DigiEyeIntent()
    object GmailDelete : DigiEyeIntent()
    object GmailArchive : DigiEyeIntent()

    // --- Audio recording ---
    data class AudioStartRecording(val name: String? = null) : DigiEyeIntent()
    object AudioStopRecording : DigiEyeIntent()
    object AudioTranscribe : DigiEyeIntent()

    // --- Settings ---
    data class SettingsSetAudioLevel(val level: String) : DigiEyeIntent()
    data class SettingsToggleWakeWord(val enabled: Boolean) : DigiEyeIntent()
    object SettingsShow : DigiEyeIntent()

    // --- General ---
    data class GeneralQuestion(val query: String) : DigiEyeIntent()
    data class Unsupported(val description: String) : DigiEyeIntent()

    // --- System ---
    object Help : DigiEyeIntent()
    object WhereAmI : DigiEyeIntent()
    object Cancel : DigiEyeIntent()
    object GoBack : DigiEyeIntent()
    object Repeat : DigiEyeIntent()

    // --- Fallback: existing screen-describe behavior ---
    object DescribeScreen : DigiEyeIntent()

    enum class Direction { NEXT, PREVIOUS }
}
