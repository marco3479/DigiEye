package com.digieye.adapters

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.digieye.core.PermissionHelper

class ContactsAdapter(private val context: Context) {

    companion object {
        private const val TAG = "ContactsAdapter"
        private const val MAX_RESULTS = 5
        private const val CONTACTS_READ_REQUEST_KEY = "contacts_read"
        private const val CONTACTS_WRITE_REQUEST_KEY = "contacts_write"
    }

    data class Contact(
        val id: Long,
        val displayName: String,
        val lookupKey: String
    )

    data class PhoneNumber(
        val number: String,
        val label: String
    )

    private val permissionHelper = PermissionHelper(context)

    fun searchByName(name: String): List<Contact> {
        if (!ensureReadContactsPermission()) return emptyList()

        val contacts = mutableListOf<Contact>()
        try {
            val uri = ContactsContract.Contacts.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.LOOKUP_KEY
            )
            val selection = "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?"
            val selectionArgs = arrayOf("%$name%")
            val sortOrder = "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC"

            context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                val lookupIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.LOOKUP_KEY)

                var count = 0
                while (cursor.moveToNext() && count < MAX_RESULTS) {
                    contacts.add(
                        Contact(
                            id = cursor.getLong(idIdx),
                            displayName = cursor.getString(nameIdx) ?: "Unknown",
                            lookupKey = cursor.getString(lookupIdx) ?: ""
                        )
                    )
                    count++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error searching contacts: ${e.message}", e)
        }
        return contacts
    }

    fun getPhoneNumbers(contactName: String): List<PhoneNumber> {
        if (!ensureReadContactsPermission()) return emptyList()

        return phoneNumbersFor(searchByName(contactName))
    }

    fun phoneNumbersFor(contacts: List<Contact>): List<PhoneNumber> {
        val numbers = mutableListOf<PhoneNumber>()
        if (contacts.isEmpty()) return numbers

        for (contact in contacts) {
            try {
                val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL
                )
                val selection = "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?"
                val selectionArgs = arrayOf(contact.id.toString())

                context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                    val numberIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val typeIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.TYPE)
                    val labelIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.LABEL)

                    while (cursor.moveToNext()) {
                        val number = cursor.getString(numberIdx) ?: continue
                        val type = cursor.getInt(typeIdx)
                        val customLabel = cursor.getString(labelIdx)
                        val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                            context.resources, type, customLabel
                        ).toString()
                        numbers.add(PhoneNumber(number = number, label = label))
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error getting phone numbers: ${e.message}", e)
            }
        }
        return numbers
    }

    fun getEmailAddresses(contactName: String): List<String> {
        if (!ensureReadContactsPermission()) return emptyList()

        val emails = mutableListOf<String>()
        val contacts = searchByName(contactName)
        if (contacts.isEmpty()) return emails

        for (contact in contacts) {
            try {
                val uri = ContactsContract.CommonDataKinds.Email.CONTENT_URI
                val projection = arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS)
                val selection = "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?"
                val selectionArgs = arrayOf(contact.id.toString())

                context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                    val emailIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
                    while (cursor.moveToNext()) {
                        cursor.getString(emailIdx)?.let { emails.add(it) }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error getting emails: ${e.message}", e)
            }
        }
        return emails
    }

    fun findDisplayNameByNumber(phoneNumber: String): String? {
        if (phoneNumber.isBlank()) return null
        if (!hasReadContactsPermission()) return null

        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber)
            )
            val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(
                        cursor.getColumnIndexOrThrow(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    )
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error finding contact for $phoneNumber: ${e.message}", e)
            null
        }
    }

    fun addContact(): String {
        val permissionMessage = ensureWriteContactsPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                type = ContactsContract.RawContacts.CONTENT_TYPE
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opening the new contact form. Fill in the details and save."
        } catch (e: Exception) {
            Log.e(TAG, "Error launching add contact: ${e.message}", e)
            "Sorry, I couldn't open the contacts app."
        }
    }

    fun getContactDetails(name: String): String {
        val permissionMessage = ensureReadContactsPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val contacts = searchByName(name)

        if (contacts.isEmpty()) {
            return "I didn't find any contacts matching '$name'."
        }

        val sb = StringBuilder()
        for (contact in contacts) {
            sb.append("${contact.displayName}. ")

            // Phone numbers
            val numbers = mutableListOf<PhoneNumber>()
            try {
                val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL
                )
                val selection = "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?"
                val selectionArgs = arrayOf(contact.id.toString())

                context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                    val numberIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val typeIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.TYPE)
                    val labelIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.LABEL)

                    while (cursor.moveToNext()) {
                        val number = cursor.getString(numberIdx) ?: continue
                        val type = cursor.getInt(typeIdx)
                        val customLabel = cursor.getString(labelIdx)
                        val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                            context.resources, type, customLabel
                        ).toString()
                        numbers.add(PhoneNumber(number = number, label = label))
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error getting phone numbers for details: ${e.message}", e)
            }

            if (numbers.isNotEmpty()) {
                sb.append("Phone: ")
                numbers.forEach { sb.append("${it.label} ${it.number}. ") }
            }

            // Email addresses
            val emails = mutableListOf<String>()
            try {
                val uri = ContactsContract.CommonDataKinds.Email.CONTENT_URI
                val projection = arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS)
                val selection = "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?"
                val selectionArgs = arrayOf(contact.id.toString())

                context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                    val emailIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
                    while (cursor.moveToNext()) {
                        cursor.getString(emailIdx)?.let { emails.add(it) }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error getting emails for details: ${e.message}", e)
            }

            if (emails.isNotEmpty()) {
                sb.append("Email: ${emails.joinToString(", ")}. ")
            }

            if (numbers.isEmpty() && emails.isEmpty()) {
                sb.append("No phone numbers or email addresses saved. ")
            }

            sb.append("\n")
        }

        return if (contacts.size > 1) {
            "I found ${contacts.size} contacts matching '$name'. ${sb.toString().trim()}"
        } else {
            sb.toString().trim()
        }
    }

    fun getReadContactsPermissionMessageIfNeeded(): String? = ensureReadContactsPermissionMessage()

    private fun ensureReadContactsPermission(): Boolean {
        return permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.READ_CONTACTS),
            explanation = "DigiEye needs permission to read your contacts. The system will ask you now.",
            requestKey = CONTACTS_READ_REQUEST_KEY
        ) == PermissionHelper.PermissionStatus.GRANTED
    }

    private fun hasReadContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureReadContactsPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.READ_CONTACTS),
            explanation = "DigiEye needs permission to read your contacts. The system will ask you now.",
            requestKey = CONTACTS_READ_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs contact permission to do that. The system should ask you now.",
            deniedMessage = "I need contact permission to do that. You can enable it in Settings."
        )
    }

    private fun ensureWriteContactsPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.WRITE_CONTACTS),
            explanation = "DigiEye needs permission to add contacts. The system will ask you now.",
            requestKey = CONTACTS_WRITE_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs contact permission to do that. The system should ask you now.",
            deniedMessage = "I need contact permission to do that. You can enable it in Settings."
        )
    }
}
