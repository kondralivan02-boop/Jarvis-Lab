package io.jarvis.mobile.contacts

import android.content.Context
import android.provider.ContactsContract

class ContactResolver(private val context: Context) {

    data class ResolvedContact(
        val displayName: String,
        val number: String
    )

    fun resolveUniquePhone(name: String): ResolvedContact {
        val queryName = name.trim()
        require(queryName.isNotBlank()) { "Contact name is empty" }

        data class Match(
            val displayName: String,
            val number: String,
            val primary: Boolean
        )

        val matches = mutableListOf<Match>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
            ),
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
            arrayOf("%$queryName%"),
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY + " DESC"
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
            )
            val numberIndex = cursor.getColumnIndexOrThrow(
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val primaryIndex = cursor.getColumnIndexOrThrow(
                ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
            )

            while (cursor.moveToNext()) {
                val displayName = cursor.getString(nameIndex).orEmpty().trim()
                val number = cursor.getString(numberIndex).orEmpty().trim()

                if (displayName.isNotBlank() && number.isNotBlank()) {
                    matches += Match(
                        displayName = displayName,
                        number = number,
                        primary = cursor.getInt(primaryIndex) == 1
                    )
                }
            }
        }

        require(matches.isNotEmpty()) {
            "Contact not found: $queryName"
        }

        val exact = matches.filter {
            it.displayName.equals(queryName, ignoreCase = true)
        }
        val candidates = if (exact.isNotEmpty()) exact else matches

        val uniqueNames = candidates
            .map { it.displayName }
            .distinctBy { it.lowercase() }

        require(uniqueNames.size == 1) {
            "Contact name is ambiguous: " +
                uniqueNames.take(5).joinToString()
        }

        fun normalizedNumber(value: String): String =
            value.filter { it.isDigit() || it == '+' }

        val uniqueNumbers = candidates
            .distinctBy { normalizedNumber(it.number) }

        val chosen = when {
            uniqueNumbers.size == 1 ->
                uniqueNumbers.single()

            else -> {
                val primaryNumbers = uniqueNumbers
                    .filter { it.primary }

                require(primaryNumbers.size == 1) {
                    "Contact has multiple phone numbers: " +
                        uniqueNames.single()
                }

                primaryNumbers.single()
            }
        }

        return ResolvedContact(
            displayName = chosen.displayName,
            number = chosen.number
        )
    }
}
