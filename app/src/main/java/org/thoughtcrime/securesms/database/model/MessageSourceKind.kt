package org.thoughtcrime.securesms.database.model

/** Describes how locally stored message source metadata was authenticated. */
enum class MessageSourceKind(val databaseValue: Int) {
  UNKNOWN(0),
  INCOMING_CIPHER(1),
  SYNCED_SENT_TRANSCRIPT(2);

  companion object {
    fun fromDatabaseValue(value: Int): MessageSourceKind = values().firstOrNull { it.databaseValue == value } ?: UNKNOWN
  }
}
