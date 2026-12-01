package com.digieye.adapters

import android.Manifest
import android.content.Context
import android.net.Uri
import android.telephony.SmsManager
import android.util.Log
import com.digieye.core.PermissionHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SmsAdapter(private val context: Context, private val contactsAdapter: ContactsAdapter) {

    companion object {
        private const val TAG = "SmsAdapter"
        private const val PAGE_SIZE = 5
        private const val SMS_SEND_REQUEST_KEY = "sms_send"
        private const val SMS_READ_REQUEST_KEY = "sms_read"
    }

    data class SmsMessage(
        val address: String,
        val contactName: String?,
        val body: String,
        val date: String,
        val dateMs: Long
    )

    private var cachedMessages: List<SmsMessage> = emptyList()
    private var currentIndex: Int = 0
    private var lastReadAddress: String? = null
    private val permissionHelper = PermissionHelper(context)

    fun sendSms(contact: String, message: String): String {
        val permissionMessage = ensureSendSmsPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val numbers = contactsAdapter.getPhoneNumbers(contact)
            if (numbers.isEmpty()) {
                return "I didn't find any phone numbers for '$contact'."
            }

            val number = if (numbers.size > 1) {
                val sb = StringBuilder("I found multiple numbers for '$contact'. Which one? ")
                numbers.forEachIndexed { index, phone ->
                    sb.append("${index + 1}: ${phone.label} ${phone.number}. ")
                }
                return sb.toString()
            } else {
                numbers[0].number
            }

            val smsManager = SmsManager.getDefault()
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(number, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(number, null, message, null, null)
            }

            "Message sent to $contact at $number: \"$message\""
        } catch (e: Exception) {
            Log.e(TAG, "Error sending SMS: ${e.message}", e)
            "Sorry, I couldn't send the message to $contact."
        }
    }

    fun readInbox(): String {
        val permissionMessage = ensureReadSmsPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val messages = mutableListOf<SmsMessage>()
            val uri = Uri.parse("content://sms/inbox")
            val projection = arrayOf("address", "body", "date")
            val sortOrder = "date DESC"

            context.contentResolver.query(uri, projection, null, null, sortOrder)?.use { cursor ->
                val addressIdx = cursor.getColumnIndexOrThrow("address")
                val bodyIdx = cursor.getColumnIndexOrThrow("body")
                val dateIdx = cursor.getColumnIndexOrThrow("date")

                while (cursor.moveToNext()) {
                    val address = cursor.getString(addressIdx) ?: "Unknown"
                    val body = cursor.getString(bodyIdx) ?: ""
                    val dateMs = cursor.getLong(dateIdx)
                    val dateFormat = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                    val date = dateFormat.format(Date(dateMs))

                    val contactName = resolveContactName(address)

                    messages.add(
                        SmsMessage(
                            address = address,
                            contactName = contactName,
                            body = body,
                            date = date,
                            dateMs = dateMs
                        )
                    )
                }
            }

            cachedMessages = messages
            currentIndex = 0

            if (messages.isEmpty()) {
                return "No messages in your inbox."
            }

            formatPage()
        } catch (e: Exception) {
            Log.e(TAG, "Error reading inbox: ${e.message}", e)
            "Sorry, I couldn't read your messages."
        }
    }

    fun readMore(): String {
        if (cachedMessages.isEmpty()) {
            return "No messages loaded. Say 'read messages' first."
        }

        if (currentIndex >= cachedMessages.size) {
            return "No more messages."
        }

        return formatPage()
    }

    fun reply(message: String): String {
        val address = lastReadAddress
            ?: return "No recent message to reply to. Say 'read messages' first."

        val permissionMessage = ensureSendSmsPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val smsManager = SmsManager.getDefault()
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(address, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(address, null, message, null, null)
            }

            val contactName = resolveContactName(address)
            val displayName = contactName ?: address
            "Reply sent to $displayName: \"$message\""
        } catch (e: Exception) {
            Log.e(TAG, "Error replying to SMS: ${e.message}", e)
            "Sorry, I couldn't send the reply."
        }
    }

    private fun formatPage(): String {
        val end = minOf(currentIndex + PAGE_SIZE, cachedMessages.size)
        val page = cachedMessages.subList(currentIndex, end)

        val sb = StringBuilder()
        if (currentIndex == 0) {
            sb.append("Your latest messages. ")
        } else {
            sb.append("More messages. ")
        }

        page.forEachIndexed { index, msg ->
            val displayName = msg.contactName ?: msg.address
            val preview = if (msg.body.length > 80) msg.body.substring(0, 80) + "..." else msg.body
            sb.append("${currentIndex + index + 1}: From $displayName, ${msg.date}. $preview. ")
        }

        // Track the first message's address for reply
        if (currentIndex == 0 && page.isNotEmpty()) {
            lastReadAddress = page[0].address
        }

        currentIndex = end

        if (currentIndex < cachedMessages.size) {
            sb.append("Say 'read more' for older messages.")
        } else {
            sb.append("That's all your messages.")
        }

        return sb.toString()
    }

    private fun resolveContactName(phoneNumber: String): String? {
        return try {
            val uri = Uri.withAppendedPath(
                android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber)
            )
            val projection = arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME)
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(
                        cursor.getColumnIndexOrThrow(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME)
                    )
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error resolving contact name for $phoneNumber: ${e.message}", e)
            null
        }
    }

    private fun ensureSendSmsPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(
                Manifest.permission.SEND_SMS,
                Manifest.permission.READ_CONTACTS
            ),
            explanation = "DigiEye needs text and contact permissions to send messages. The system will ask you now.",
            requestKey = SMS_SEND_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs text message permission to do that. The system should ask you now.",
            deniedMessage = "I need text message permission to do that. You can enable it in Settings."
        )
    }

    private fun ensureReadSmsPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(
                Manifest.permission.READ_SMS,
                Manifest.permission.READ_CONTACTS
            ),
            explanation = "DigiEye needs message and contact permissions to read your texts. The system will ask you now.",
            requestKey = SMS_READ_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs message permission to do that. The system should ask you now.",
            deniedMessage = "I need message permission to do that. You can enable it in Settings."
        )
    }
}
